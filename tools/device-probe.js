#!/usr/bin/env node
'use strict';

/**
 * Prints the device facts the other tools check by hand.
 *
 * A D-pad or focus investigation usually starts with a handful of one-line
 * adb checks: is the soft keyboard up, is the app process alive, what does a
 * tagged log say, is this a TV, which ABI is it? This probe wraps those in one
 * command so the answer is repeatable and the parsing is tested.
 *
 * Only one AVD may run at a time, so the probe uses the single connected device
 * and refuses to guess when more than one is attached.
 *
 *     node tools\device-probe.js -Action info
 *     node tools\device-probe.js -Action ime
 *     node tools\device-probe.js -Action pid -Package com.karako.pdfr
 *     node tools\device-probe.js -Action log -Tag PDFrDpad -Lines 40 -Clear
 *     node tools\device-probe.js -Action focus
 *     node tools\device-probe.js -Action selftest
 *
 * `selftest` needs no device: it checks the pure parsers in
 * `lib/diagnostics.js` against fixture text.
 */

const assert = require('node:assert');
const {
    parseCli,
    resolveAdb,
    runMain,
    say,
    step,
    warn,
} = require('./lib/common');
const { adbArgs, invokeAdb, pickDevice } = require('./lib/adb');
const { dumpUi, focusedCaption } = require('./lib/ui');
const {
    isTelevisionCharacteristics,
    parseImeState,
    parsePid,
    tailLines,
} = require('./lib/diagnostics');

const SPEC = {
    Action: { type: 'string', default: 'info' },
    Package: { type: 'string', default: 'com.karako.pdfr' },
    Tag: { type: 'string', default: '' },
    Lines: { type: 'int', default: 40 },
    Clear: { type: 'bool', default: false },
    Serial: { type: 'string', default: '' },
};

function getprop(adb, serial, name) {
    return invokeAdb(adb, adbArgs(serial, ['shell', 'getprop', name])).trim();
}

function showFlag(value) {
    if (value === null) return '(not reported)';
    return value ? 'true' : 'false';
}

function infoAction(adb, serial) {
    const model = getprop(adb, serial, 'ro.product.model');
    const sdk = getprop(adb, serial, 'ro.build.version.sdk');
    const abi = getprop(adb, serial, 'ro.product.cpu.abi');
    const characteristics = getprop(adb, serial, 'ro.build.characteristics');
    const television = isTelevisionCharacteristics(characteristics);

    say(`serial: ${serial}`);
    say(`model: ${model || '(unknown)'}`);
    say(`sdk: ${sdk || '(unknown)'}`);
    say(`abi: ${abi || '(unknown)'}`);
    say(`characteristics: ${characteristics || '(none)'}`);
    say(`device: ${television ? 'television' : 'not a television'}`);
    if (!television) {
        say('hint: the TV behaviour tests skip on this device.');
    }
}

function imeAction(adb, serial) {
    const text = invokeAdb(adb, adbArgs(serial, ['shell', 'dumpsys', 'input_method']));
    const state = parseImeState(text);

    say(`inputShown: ${showFlag(state.shown)}`);
    say(`showRequested: ${showFlag(state.showRequested)}`);
    say(`method: ${state.method || '(none)'}`);
    say(`servedView: ${state.servedView || '(none)'}`);

    if (state.shown === true) {
        warn(
            'The soft keyboard is up. An IME consumes DPAD_UP/DPAD_DOWN before '
            + 'Compose sees them, so a focused field will trap the remote.',
        );
    }
}

function pidAction(adb, serial, packageName) {
    const text = invokeAdb(adb, adbArgs(serial, ['shell', 'pidof', packageName]));
    const pid = parsePid(text);
    say(pid === null ? `${packageName} is not running` : `${packageName} pid=${pid}`);
}

function logAction(adb, serial, cli) {
    if (cli.Clear) {
        invokeAdb(adb, adbArgs(serial, ['logcat', '-c']));
        say('logcat cleared');
    }
    const args = ['logcat', '-d'];
    if (cli.Tag) args.push('-s', `${cli.Tag}:D`);
    const text = invokeAdb(adb, adbArgs(serial, args));
    const lines = tailLines(text, cli.Lines);
    if (lines.length === 0) {
        say(cli.Tag ? `(no lines for tag ${cli.Tag})` : '(no log lines)');
        return;
    }
    say(lines.join('\n'));
}

function focusAction(adb, serial) {
    const nodes = dumpUi(adb, serial);
    if (nodes.length === 0) {
        throw new Error('The accessibility tree was empty. Is a window on screen?');
    }
    const caption = focusedCaption(nodes);
    say(caption === null ? 'focused: none' : `focused: [${caption}]`);
}

function selftest() {
    const sample = [
        'mCurMethodId=com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME',
        'mInputShown=true',
        'mShowRequested=true',
        'mServedView=androidx.compose.ui.platform.AndroidComposeView{abc VFED..... .F...... 0,0-880,1080}',
        'mFallbackInputConnection=null',
    ].join('\n');
    const ime = parseImeState(sample);
    assert.strictEqual(ime.shown, true, 'mInputShown=true must parse as true');
    assert.strictEqual(ime.showRequested, true, 'mShowRequested=true must parse as true');
    assert.strictEqual(
        ime.method,
        'com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME',
    );
    assert.ok(ime.servedView && ime.servedView.startsWith('androidx.compose.ui.platform'));
    say('[OK] parseImeState reads shown, requested, method and served view');

    const hidden = parseImeState('mInputShown=false\nmShowRequested=false');
    assert.strictEqual(hidden.shown, false);
    assert.strictEqual(hidden.method, null);
    say('[OK] parseImeState returns null for fields the build did not print');

    assert.strictEqual(parsePid('12345\n'), 12345);
    assert.strictEqual(parsePid('  6789  '), 6789);
    assert.strictEqual(parsePid(''), null);
    assert.strictEqual(parsePid('not running'), null);
    say('[OK] parsePid reads a pid or reports none');

    assert.strictEqual(isTelevisionCharacteristics('tv,leanback'), true);
    assert.strictEqual(isTelevisionCharacteristics('default'), false);
    assert.strictEqual(isTelevisionCharacteristics(''), false);
    say('[OK] isTelevisionCharacteristics recognises a TV');

    assert.deepStrictEqual(tailLines('a\nb\nc\n', 2), ['b', 'c']);
    assert.deepStrictEqual(tailLines('a\n\nb\n', 0), ['a', 'b']);
    say('[OK] tailLines keeps the requested tail and drops blanks');

    return 0;
}

function main(argv) {
    const cli = parseCli(argv, SPEC);
    const action = String(cli.Action).toLowerCase();

    if (action === 'selftest') return selftest();

    const adb = resolveAdb();
    const serial = pickDevice(adb, cli.Serial);

    step(`Device: ${serial}`);
    switch (action) {
        case 'info':
            infoAction(adb, serial);
            break;
        case 'ime':
            imeAction(adb, serial);
            break;
        case 'pid':
            pidAction(adb, serial, cli.Package);
            break;
        case 'log':
            logAction(adb, serial, cli);
            break;
        case 'focus':
            focusAction(adb, serial);
            break;
        default:
            throw new Error(
                `Unknown action '${cli.Action}'. Choose info, ime, pid, log, focus or selftest.`,
            );
    }
    return 0;
}

if (require.main === module) runMain(() => main(process.argv.slice(2)));

module.exports = { main, selftest };
