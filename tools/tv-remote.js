#!/usr/bin/env node
'use strict';

/**
 * Drives a television remote through adb and reads the focus back.
 *
 * A D-pad problem is hard to see in a screenshot: the focus ring can sit on a
 * row while the accessibility tree still reports the previous one, and a text
 * field can swallow the key entirely. This probe prints what the focused
 * control really is, walks the D-pad one step at a time, and opens a fixture
 * directly so a check starts from a known screen.
 *
 * Only one AVD may run at a time, so the probe uses the single connected device
 * and refuses to guess when more than one is attached.
 *
 *     node tools\tv-remote.js -Action dump
 *     node tools\tv-remote.js -Action dump -All
 *     node tools\tv-remote.js -Action walk -Steps 12
 *     node tools\tv-remote.js -Action key -Keys RIGHT,DOWN,CENTER
 *     node tools\tv-remote.js -Action open -Fixture sample.pdf
 *     node tools\tv-remote.js -Action stop
 *
 * `open` copies the fixture into the app's cache with `run-as`, so it needs a
 * debuggable build (the debug APK is). It sends ACTION_VIEW, which is the same
 * path the "Open with" menu uses.
 */

const path = require('node:path');
const {
    REPO_ROOT,
    ensureFixtures,
    fixturesDir,
    isFile,
    parseCli,
    resolveAdb,
    runMain,
    say,
    sleep,
    step,
} = require('./lib/common');
const { adbArgs, invokeAdb, pickDevice } = require('./lib/adb');
const { dumpUi, focusedCaption, labelOf } = require('./lib/ui');

const APP_ID = 'com.karako.pdfr';

// Friendly names for the keys a remote sends. A full `KEYCODE_` name is
// accepted too, so the probe never limits what can be pressed.
const KEYS = {
    UP: 'KEYCODE_DPAD_UP',
    DOWN: 'KEYCODE_DPAD_DOWN',
    LEFT: 'KEYCODE_DPAD_LEFT',
    RIGHT: 'KEYCODE_DPAD_RIGHT',
    CENTER: 'KEYCODE_DPAD_CENTER',
    OK: 'KEYCODE_DPAD_CENTER',
    SELECT: 'KEYCODE_DPAD_CENTER',
    ENTER: 'KEYCODE_ENTER',
    BACK: 'KEYCODE_BACK',
    TAB: 'KEYCODE_TAB',
    MENU: 'KEYCODE_MENU',
    HOME: 'KEYCODE_HOME',
    PLAYPAUSE: 'KEYCODE_MEDIA_PLAY_PAUSE',
    INFO: 'KEYCODE_INFO',
};

const SPEC = {
    Action: { type: 'string', default: 'dump' },
    Keys: { type: 'list', default: [] },
    Steps: { type: 'int', default: 10 },
    DelayMs: { type: 'int', default: 400 },
    All: { type: 'bool', default: false },
    Fixture: { type: 'string', default: 'sample.pdf' },
    Serial: { type: 'string', default: '' },
    WaitMs: { type: 'int', default: 2500 },
};

function keyCode(name) {
    const key = String(name).trim().toUpperCase().replace(/[\s-]/g, '_');
    if (KEYS[key]) return KEYS[key];
    if (/^KEYCODE_[A-Z0-9_]+$/.test(key)) return key;
    throw new Error(`Unknown key '${name}'. Use ${Object.keys(KEYS).join(', ')} or a KEYCODE_ name.`);
}

/** Runs adb against one device, reusing the shared serial-prefix helper. */
function invoke(adb, serial, args) {
    return invokeAdb(adb, adbArgs(serial, args));
}

function sendKey(adb, serial, name) {
    invoke(adb, serial, ['shell', 'input', 'keyevent', keyCode(name)]);
}

function caption(adb, serial) {
    const value = focusedCaption(dumpUi(adb, serial));
    return value === null ? '' : value;
}

function describe(adb, serial, nodes) {
    const value = focusedCaption(nodes);
    if (value === null) {
        say('focused: none');
        return;
    }
    const focused = nodes.find((node) => node.focused === 'true');
    say(`focused: [${value}] class=${focused.class || ''} bounds=${focused.bounds || ''}`);
}

function dumpAction(adb, serial, cli) {
    const nodes = dumpUi(adb, serial);
    if (nodes.length === 0) {
        throw new Error('The accessibility tree was empty. Is a window on screen?');
    }
    describe(adb, serial, nodes);
    if (cli.All) {
        for (const node of nodes) {
            const text = labelOf(node);
            if (!text) continue;
            say(
                `  [${text}] class=${node.class || ''} bounds=${node.bounds || ''}`
                + ` focused=${node.focused} clickable=${node.clickable}`,
            );
        }
    }
}

function walkAction(adb, serial, cli) {
    let current = caption(adb, serial);
    say(`start: [${current}]`);
    for (let index = 1; index <= cli.Steps; index += 1) {
        sendKey(adb, serial, 'DOWN');
        sleep(cli.DelayMs);
        const next = caption(adb, serial);
        const note = next === current ? ' (unchanged)' : '';
        say(`down ${index}: [${next}]${note}`);
        current = next;
    }
}

function keyAction(adb, serial, cli) {
    if (cli.Keys.length === 0) {
        throw new Error('Pass -Keys with one or more names, for example -Keys RIGHT,DOWN,CENTER.');
    }
    let current = caption(adb, serial);
    say(`start: [${current}]`);
    for (const name of cli.Keys) {
        sendKey(adb, serial, name);
        sleep(cli.DelayMs);
        current = caption(adb, serial);
        say(`${name}: [${current}]`);
    }
}

function resolveFixture(name) {
    const candidates = [];
    if (path.isAbsolute(name)) {
        candidates.push(name);
    } else {
        candidates.push(path.resolve(process.cwd(), name));
        candidates.push(path.resolve(REPO_ROOT, name));
        candidates.push(path.resolve(fixturesDir(), name));
    }

    for (const candidate of candidates) {
        if (isFile(candidate)) return candidate;
    }

    // The generated samples live under build\test-fixtures, which a clean build
    // removes. Regenerate them before giving up.
    if (!path.isAbsolute(name)) {
        ensureFixtures();
        const generated = path.resolve(fixturesDir(), name);
        if (isFile(generated)) return generated;
    }

    throw new Error(
        `Fixture not found: ${name}. Run node tools\\make_test_files.js (or `
        + 'tools\\push-fixtures.bat) first, or pass a full path.',
    );
}

function openAction(adb, serial, cli) {
    const fixture = resolveFixture(cli.Fixture);
    const name = path.basename(fixture);
    const remoteTemp = `/data/local/tmp/${name}`;

    step(`Pushing ${name} to the app cache...`);
    invoke(adb, serial, ['push', fixture, remoteTemp]);
    invoke(adb, serial, ['shell', 'run-as', APP_ID, 'cp', remoteTemp, `cache/${name}`]);
    invoke(adb, serial, ['shell', 'rm', '-f', remoteTemp]);
    invoke(adb, serial, ['shell', 'am', 'force-stop', APP_ID]);

    // A file:// URI inside the app's own cache is readable without a content
    // provider grant, and ACTION_VIEW is the same path "Open with" uses.
    const uri = `file:///data/user/0/${APP_ID}/cache/${name}`;
    invoke(adb, serial, [
        'shell', 'am', 'start',
        '-a', 'android.intent.action.VIEW',
        '-d', uri,
        '-n', `${APP_ID}/.MainActivity`,
    ]);
    sleep(cli.WaitMs);

    say(`opened: ${name}`);
    say(`focused: [${caption(adb, serial)}]`);
}

function stopAction(adb, serial) {
    invoke(adb, serial, ['shell', 'am', 'force-stop', APP_ID]);
    say(`stopped: ${APP_ID}`);
}

function infoAction(adb, serial) {
    const characteristics = invoke(adb, serial, ['shell', 'getprop', 'ro.build.characteristics']).trim();
    const sdk = invoke(adb, serial, ['shell', 'getprop', 'ro.build.version.sdk']).trim();
    say(`serial: ${serial}`);
    say(`sdk: ${sdk}`);
    say(`characteristics: ${characteristics || '(none)'}`);
    say(
        characteristics.split(',').includes('tv')
            ? 'device: television'
            : 'device: not a television (TvInputInstrumentedTest will skip)',
    );
    say(`focused: [${caption(adb, serial)}]`);
}

function main(argv) {
    const cli = parseCli(argv, SPEC);
    const adb = resolveAdb();
    const serial = pickDevice(adb, cli.Serial);
    const action = String(cli.Action).toLowerCase();

    step(`Device: ${serial}`);
    switch (action) {
        case 'dump':
            dumpAction(adb, serial, cli);
            break;
        case 'walk':
            walkAction(adb, serial, cli);
            break;
        case 'key':
        case 'keys':
            keyAction(adb, serial, cli);
            break;
        case 'open':
            openAction(adb, serial, cli);
            break;
        case 'stop':
            stopAction(adb, serial);
            break;
        case 'info':
            infoAction(adb, serial);
            break;
        default:
            throw new Error(
                `Unknown action '${cli.Action}'. Choose dump, walk, key, open, stop or info.`,
            );
    }
    return 0;
}

if (require.main === module) runMain(() => main(process.argv.slice(2)));

module.exports = {
    keyCode,
    pickDevice,
};
