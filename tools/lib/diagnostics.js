'use strict';

/**
 * Pure parsers for the device diagnostics the tools print.
 *
 * Keeping the parsing separate from adb means the shapes can be tested without
 * an emulator (see `tools/device-probe.js -Action selftest`), and the probe and
 * any future test can share the same interpretation.
 */

/**
 * Reads the fields of `dumpsys input_method` that explain whether the soft
 * keyboard is up and which view it is attached to.
 *
 * Returns `null` for a field the build did not print, so an older or newer
 * Android release cannot be mistaken for "the keyboard is down".
 */
function parseImeState(text) {
    const body = String(text || '');
    const flag = (name) => {
        const match = new RegExp(`${name}=(true|false)`).exec(body);
        return match ? match[1] === 'true' : null;
    };
    const value = (name) => {
        const match = new RegExp(`${name}=(\\S+)`).exec(body);
        return match ? match[1] : null;
    };
    return {
        shown: flag('mInputShown'),
        showRequested: flag('mShowRequested'),
        method: value('mCurMethodId'),
        servedView: value('mServedView'),
    };
}

/** Returns the first PID in `pidof <package>` output, or null when it is not running. */
function parsePid(text) {
    const match = /(?:^|\s)(\d+)(?:\s|$)/.exec(String(text || '').trim());
    return match ? Number(match[1]) : null;
}

/** True when `ro.build.characteristics` lists `tv` (a leanback device). */
function isTelevisionCharacteristics(text) {
    return String(text || '')
        .split(',')
        .map((part) => part.trim())
        .includes('tv');
}

/** Keeps the last [count] non-empty lines of a log capture. */
function tailLines(text, count) {
    const lines = String(text || '').split(/\r?\n/).filter((line) => line.length > 0);
    return count > 0 ? lines.slice(-count) : lines;
}

module.exports = {
    isTelevisionCharacteristics,
    parseImeState,
    parsePid,
    tailLines,
};
