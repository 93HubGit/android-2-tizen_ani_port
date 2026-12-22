/* SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Patrick and the Tessel contributors. See NOTICE.
 * Modified 2026-12-22 for Anilife-Tizen; extracted from player.js at 473b02440508eaf496850f950820fe15b19b552d. */
(function(root){'use strict';
    /* SRT/VTT timecode line, e.g. "00:01:02,500 --> 00:01:05,000" (both ,
     * and . decimals accepted).  VTT also allows a 2-field "MM:SS.mmm" form
     * with no hours, so the hours group is optional. */
    var TIMECODE_RE =
        /(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})/;

    function tcToSecs(h, m, s, frac) {
        // frac is the raw decimal digits — normalise to milliseconds.
        var f = String(frac || '0');
        while (f.length < 3) f += '0';
        f = f.slice(0, 3);
        return (+h || 0) * 3600 + (+m || 0) * 60 + (+s || 0) + (+f) / 1000;
    }

    function parseSrtCues(srt) {
        var out = [];
        // Strip a leading UTF-8 BOM and CRs, then split into blank-line-
        // separated blocks.  We scan each block for the timecode line rather
        // than assuming it's the first/second line, so an optional numeric
        // index, a VTT cue identifier, a stray leading blank line, or a NOTE
        // block don't throw the parse off (the old code dropped the first
        // cue whenever a blank line led the block).
        var clean = String(srt || '').replace(/^\uFEFF/, '').replace(/\r/g, '');
        var blocks = clean.split(/\n\n+/);
        for (var i = 0; i < blocks.length; i++) {
            var lines = blocks[i].split('\n');
            var tcIdx = -1, m = null;
            for (var j = 0; j < lines.length; j++) {
                m = TIMECODE_RE.exec(lines[j]);
                if (m) { tcIdx = j; break; }
            }
            if (tcIdx < 0) continue;
            var start = tcToSecs(m[1], m[2], m[3], m[4]);
            var end   = tcToSecs(m[5], m[6], m[7], m[8]);
            var text  = lines.slice(tcIdx + 1).join('\n').trim();
            if (text && end > start) out.push({ start: start, end: end, text: text });
        }
        return out;
    }
    function parseVttCues(vtt) {
        // Strip the WEBVTT header line then treat the body like SRT —
        // parseSrtCues handles the rest (blank lines, cue ids, dot/comma).
        var body = String(vtt || '').replace(/^\uFEFF/, '').replace(/^WEBVTT[^\n]*\n/, '');
        return parseSrtCues(body);
    }
    function parseAssCues(ass) {
        var out = [];
        var lines = String(ass || '').replace(/^\uFEFF/, '').replace(/\r/g, '').split('\n');
        var fmt = null;
        var inEvents = false;
        /* [V4+ Styles] gives each cue its default colour and weight; inline
         * {\c&H..&} overrides are layered on top per cue below. */
        // Standalone plain-text fallback; no JASSUB or AssStyle vendor dependencies.

        for (var i = 0; i < lines.length; i++) {
            var l = lines[i].trim();
            if (l.charAt(0) === '[' && l.charAt(l.length - 1) === ']') {
                inEvents = (l.toLowerCase() === '[events]');
                continue;
            }
            if (!inEvents) continue;

            if (l.toLowerCase().indexOf('format:') === 0) {
                fmt = l.substring(7).split(',').map(function (s) { return s.trim().toLowerCase(); });
                continue;
            }
            if (l.toLowerCase().indexOf('dialogue:') !== 0) continue;
            if (!fmt) fmt = ['layer','start','end','style','name','marginl','marginr','marginv','effect','text'];

            // Split into fmt.length-1 comma fields; the remainder is the Text
            // field (which itself may contain commas).
            var rest = l.substring(9).trim();
            var parts = [];
            var idx = 0;
            for (var k = 0; k < fmt.length - 1; k++) {
                var comma = rest.indexOf(',', idx);
                if (comma < 0) break;
                parts.push(rest.substring(idx, comma));
                idx = comma + 1;
            }
            parts.push(rest.substring(idx));

            var sI = fmt.indexOf('start'), eI = fmt.indexOf('end'), tI = fmt.indexOf('text');
            if (sI < 0 || eI < 0 || tI < 0) continue;

            var start = assTimeToSecs(parts[sI]);
            var end   = assTimeToSecs(parts[eI]);
            if (start == null || end == null || end <= start) continue;

            var rawText = parts[tI] || '';

            var text, runs = null;
            text = rawText
                .replace(/\{[^}]*\}/g, '')
                .replace(/\\N/gi, '\n')
                .replace(/\\h/gi, ' ')
                .replace(/<[^>]+>/g, '')
                .trim();

            /* Position the cue into a band (top / middle / bottom) from its
             * \an/\a override or non-default style Alignment; a plain
             * bottom-default line gets band null so it still follows the
             * user's subtitlePosition setting.  See AssStyle.resolvePosition. */
            var pos = {band:null, halign:null};

            if (text) out.push({ start: start, end: end, text: text, runs: runs,
                                 band: pos.band, halign: pos.halign });
        }
        // ASS dialogue lines aren't required to be in chronological order;
        // the poller's scan assumes sorted cues, so sort by start.
        out.sort(function (a, b) { return a.start - b.start; });
        return out;
    }
    function assTimeToSecs(t) {
        var m = /^\s*(\d+):(\d{1,2}):(\d{1,2})[.,](\d{1,3})\s*$/.exec(String(t || ''));
        if (!m) return null;
        return tcToSecs(m[1], m[2], m[3], m[4]);
    }

// Adapted from Tessel extPoll: sorted cues, all overlapping lines.
function activeCues(cues,t) {
    var active = [];
    for (var i = 0; i < cues.length; i++) {
        if (cues[i].start > t) break;
        if (t < cues[i].end) active.push(cues[i]);
    }
    return active;
}
// Adapted from Tessel getTracks / parseAvExtraInfo: firmware spelling varies.
function nativeTracks(av) {
    var current = [], all = [];
    try { current = av.getCurrentStreamInfo() || []; } catch(e) {}
    try { all = av.getTotalTrackInfo() || []; } catch(e) {}
    var kind = t => t.type === 'SUBTITLE' ? 'TEXT' : t.type;
    return all.filter(t => ['TEXT','AUDIO'].includes(kind(t)) && Number.isInteger(t.index))
        .map(t => {
            var info = {};
            try { var obj = JSON.parse(t.extra_info || '{}'); Object.keys(obj).forEach(k => {info[k.toLowerCase()] = obj[k];}); } catch(e) {}
            var label = [info.language || info.lang || info.track_lang, info.fourcc || info.codec].filter(Boolean).join(' · ');
            return {type:kind(t), index:t.index, label:label || kind(t)+' '+t.index,
                active:current.some(c => kind(c) === kind(t) && c.index === t.index)};
        });
}
// Adapted from Tessel seekRel: avoid seeking exactly to end on AVPlay.
function nativeSeekTarget(av,deltaMs) {
    var ct = av.getCurrentTime(), d = av.getDuration();
    return Math.max(0, Math.min(d ? Math.max(0,d-1000) : ct+deltaMs, ct+deltaMs));
}
const api={parseSrtCues,parseVttCues,parseAssCues,activeCues,nativeTracks,nativeSeekTarget};
if(typeof module==='object'&&module.exports)module.exports=api;else root.TesselCues=api;
})(typeof window!=='undefined'?window:globalThis);
