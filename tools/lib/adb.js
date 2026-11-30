'use strict';

/**
 * Shared adb helpers for the PDFr tools.
 *
 * The tools are Windows-first and use only Node.js built-ins. Device selection
 * follows the one-AVD rule: when more than one device is attached the caller
 * has to choose one explicitly, so a test never runs against the wrong AVD.
 */

const { run } = require('./common');

/** Prefixes adb arguments with `-s serial` when a serial is given. */
function adbArgs(serial, rest) {
    return serial ? ['-s', serial, ...rest] : rest;
}

/** Serials of the devices adb currently reports as online. */
function connectedDevices(adb) {
    const result = run(adb, ['devices'], { allowFailure: true });
    return String(result.stdout || '')
        .split(/\r?\n/)
        .map((line) => line.match(/^(\S+)\s+device$/))
        .filter(Boolean)
        .map((match) => match[1]);
}

/**
 * Returns the serial to use.
 *
 * Only one AVD may run at a time, so an ambiguous setup is an error instead of
 * a guess. Pass `-Serial` (or an explicit serial) to choose deliberately.
 */
function pickDevice(adb, requested) {
    if (requested) return requested;

    const devices = connectedDevices(adb);
    if (devices.length === 0) {
        throw new Error(
            'No device or emulator is connected. Start one with tools\\start-emulator.bat '
            + '(add pdfr_tv for the leanback AVD).',
        );
    }
    if (devices.length > 1) {
        throw new Error(
            `${devices.length} devices are connected (${devices.join(', ')}). `
            + 'Keep one AVD running: stop the others with tools\\stop-emulator.bat, '
            + 'or pass -Serial.',
        );
    }
    return devices[0];
}

/** Runs adb and returns stdout, throwing with the command when it fails. */
function invokeAdb(adb, args, options = {}) {
    const result = run(adb, args, { allowFailure: true });
    if (result.status !== 0) {
        const detail = (result.stderr || result.stdout).trim();
        throw new Error(
            `adb failed (${result.status}): ${args.join(' ')}${detail ? `\n${detail}` : ''}`,
        );
    }
    return result.stdout;
}

/** Runs a shell command on one device. */
function adbShell(adb, serial, command, options = {}) {
    return run(adb, adbArgs(serial, ['shell', command]), options);
}

module.exports = {
    adbArgs,
    adbShell,
    connectedDevices,
    invokeAdb,
    pickDevice,
};
