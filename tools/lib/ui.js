'use strict';

/**
 * Helpers for reading the on-screen accessibility tree through
 * `uiautomator dump`.
 *
 * The dump is a flat list of `<node>` elements with attributes, which is enough
 * to find labels, bounds and the focused control without a DOM parser. The
 * tools use Node.js built-ins only, so no XML package is involved.
 */

const { run, sleep } = require('./common');
const { adbArgs } = require('./adb');

const UI_DUMP = '/sdcard/pdfr-window.xml';

function decodeEntities(value) {
    return value.replace(/&(#x?[0-9a-fA-F]+|[a-zA-Z]+);/g, (all, body) => {
        if (body.startsWith('#')) {
            const code = body[1] === 'x' || body[1] === 'X'
                ? Number.parseInt(body.slice(2), 16)
                : Number.parseInt(body.slice(1), 10);
            return Number.isFinite(code) ? String.fromCodePoint(code) : all;
        }
        const named = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" }[body];
        return named === undefined ? all : named;
    });
}

/** Turns a `uiautomator dump` document into a list of attribute objects. */
function parseNodes(xml) {
    const nodes = [];
    for (const match of String(xml).matchAll(/<node\b[^>]*>/g)) {
        const attributes = {};
        for (const pair of match[0].matchAll(/([\w:-]+)="([^"]*)"/g)) {
            attributes[pair[1]] = decodeEntities(pair[2]);
        }
        if (attributes.bounds) nodes.push(attributes);
    }
    return nodes;
}

/** Dumps the current window and returns its nodes, retrying while it animates. */
function dumpUi(adb, serial, dumpPath = UI_DUMP) {
    for (let attempt = 0; attempt < 3; attempt += 1) {
        run(adb, adbArgs(serial, ['shell', `uiautomator dump ${dumpPath}`]), {
            allowFailure: true,
        });
        const result = run(adb, adbArgs(serial, ['exec-out', 'cat', dumpPath]), {
            allowFailure: true,
        });
        const nodes = parseNodes(result.stdout || '');
        if (nodes.length > 0) return nodes;
        sleep(400);
    }
    return [];
}

function visible(node) {
    return node['visible-to-user'] !== 'false';
}

/** A node's own caption: its text, or its content description. */
function labelOf(node) {
    return String(node.text || '').trim() || String(node['content-desc'] || '').trim();
}

function boundsOf(node) {
    const match = String(node.bounds || '').match(/\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]/);
    if (!match) return null;
    return {
        left: Number(match[1]),
        top: Number(match[2]),
        right: Number(match[3]),
        bottom: Number(match[4]),
    };
}

function centerOf(node) {
    const bounds = boundsOf(node);
    if (!bounds) return null;
    return {
        x: Math.round((bounds.left + bounds.right) / 2),
        y: Math.round((bounds.top + bounds.bottom) / 2),
    };
}

function focusedNode(nodes) {
    return nodes.find((node) => node.focused === 'true') || null;
}

/**
 * The caption of the focused control.
 *
 * Compose exposes a focusable row as a container with no text of its own and
 * puts the label on a child text node. When the focused node has no caption,
 * the first labelled node inside its bounds is used, which is how a menu row or
 * a button reads on a TV.
 */
function focusedCaption(nodes) {
    const focused = focusedNode(nodes);
    if (!focused) return null;

    const own = labelOf(focused);
    if (own) return own;

    const box = boundsOf(focused);
    if (!box) return null;

    const inside = nodes.find((node) => {
        if (node === focused) return false;
        if (!labelOf(node)) return false;
        const bounds = boundsOf(node);
        return bounds !== null
            && bounds.left >= box.left
            && bounds.top >= box.top
            && bounds.right <= box.right
            && bounds.bottom <= box.bottom;
    });
    return inside ? labelOf(inside) : null;
}

module.exports = {
    boundsOf,
    centerOf,
    decodeEntities,
    dumpUi,
    focusedCaption,
    focusedNode,
    labelOf,
    parseNodes,
    visible,
};
