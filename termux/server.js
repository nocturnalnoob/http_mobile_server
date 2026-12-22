#!/usr/bin/env node
/* StreamDeck phone server - file serving + audio fix + subtitle proxy in one file.
 *
 * Run on the phone in Termux:
 *     pkg install nodejs ffmpeg
 *     node server.js 8080 /sdcard/Movies
 *
 * (or on any PC:  node server.js 8080 ~/Videos)
 *
 * Endpoints (all CORS-open, all GET):
 *   /ping                        -> {ok, ffmpeg}
 *   /api/list?path=<rel>         -> {entries:[{name,path,isDir,size}]}
 *   /raw?path=<rel>              -> file bytes (HTTP Range supported)
 *   /fix?src=<url>&t=<sec>       -> stream with video copied and audio
 *                                   re-encoded to AC3 (fixes silent DTS/
 *                                   TrueHD/FLAC/Opus on Samsung TVs)
 *   /os/search?query=&languages=&key=   -> OpenSubtitles proxy
 *   /os/download?file_id=&key=          -> raw .srt via OpenSubtitles
 */
'use strict';

var http = require('http');
var https = require('https');
var fs = require('fs');
var path = require('path');
var url = require('url');
var spawn = require('child_process').spawn;
var execFile = require('child_process').execFile;

var PORT = parseInt(process.argv[2], 10) || 8080;
// default to Android internal storage when present (run `termux-setup-storage` once)
var DEFAULT_ROOT = fs.existsSync('/sdcard') ? '/sdcard' : process.cwd();
var ROOT = path.resolve(process.argv[3] || DEFAULT_ROOT);
var OS_API = 'api.opensubtitles.com';
var UA = 'StreamDeck v1.0';
var hasFfmpeg = false;

execFile('ffmpeg', ['-version'], function (err) {
    hasFfmpeg = !err;
    if (err) console.log('WARNING: ffmpeg not found - /fix (audio conversion) is disabled.');
});

var MIME = {
    mp4: 'video/mp4', m4v: 'video/mp4', mkv: 'video/x-matroska', webm: 'video/webm',
    avi: 'video/x-msvideo', mov: 'video/quicktime', ts: 'video/mp2t', m2ts: 'video/mp2t',
    mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac', flac: 'audio/flac',
    wav: 'audio/wav', ogg: 'audio/ogg', opus: 'audio/opus',
    srt: 'text/plain; charset=utf-8', vtt: 'text/vtt', ass: 'text/plain; charset=utf-8',
    m3u8: 'application/vnd.apple.mpegurl', mpd: 'application/dash+xml'
};

function cors(extra) {
    var h = {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Headers': '*',
        'Access-Control-Allow-Methods': 'GET, HEAD, OPTIONS'
    };
    Object.keys(extra || {}).forEach(function (k) { h[k] = extra[k]; });
    return h;
}

function sendJson(res, code, obj) {
    res.writeHead(code, cors({ 'Content-Type': 'application/json' }));
    res.end(JSON.stringify(obj));
}

// Resolve a client-supplied relative path inside ROOT (no escaping).
function safePath(rel) {
    var abs = path.resolve(ROOT, String(rel || '').replace(/^\/+/, ''));
    if (abs !== ROOT && abs.indexOf(ROOT + path.sep) !== 0) return null;
    return abs;
}

function handleList(res, q) {
    var abs = safePath(q.path);
    if (!abs) return sendJson(res, 400, { error: 'bad path' });
    fs.readdir(abs, function (err, names) {
        if (err) return sendJson(res, 404, { error: 'cannot list: ' + err.code });
        var entries = [];
        var pending = names.length;
        if (!pending) return sendJson(res, 200, { entries: [] });
        names.forEach(function (name) {
            if (name.charAt(0) === '.') { if (!--pending) done(); return; }
            fs.stat(path.join(abs, name), function (e2, st) {
                if (!e2) {
                    entries.push({
                        name: name,
                        path: (q.path ? String(q.path).replace(/\/+$/, '') + '/' : '') + name,
                        isDir: st.isDirectory(),
                        size: st.isDirectory() ? null : st.size,
                        modified: st.mtimeMs || 0
                    });
                }
                if (!--pending) done();
            });
        });
        function done() {
            entries.sort(function (a, b) {
                if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
                return a.name.localeCompare(b.name);
            });
            sendJson(res, 200, { entries: entries });
        }
    });
}

function handleRaw(req, res, q) {
    var abs = safePath(q.path);
    if (!abs) return sendJson(res, 400, { error: 'bad path' });
    fs.stat(abs, function (err, st) {
        if (err || !st.isFile()) return sendJson(res, 404, { error: 'not a file' });
        var ext = path.extname(abs).slice(1).toLowerCase();
        var type = MIME[ext] || 'application/octet-stream';
        var range = req.headers.range;
        var start = 0, end = st.size - 1;
        if (range) {
            var m = range.match(/bytes=(\d*)-(\d*)/);
            if (m) {
                if (m[1]) start = parseInt(m[1], 10);
                if (m[2]) end = parseInt(m[2], 10);
                else end = st.size - 1;
            }
            if (start > end || start >= st.size) {
                res.writeHead(416, cors({ 'Content-Range': 'bytes */' + st.size }));
                return res.end();
            }
            res.writeHead(206, cors({
                'Content-Type': type,
                'Content-Length': end - start + 1,
                'Content-Range': 'bytes ' + start + '-' + end + '/' + st.size,
                'Accept-Ranges': 'bytes'
            }));
        } else {
            res.writeHead(200, cors({
                'Content-Type': type,
                'Content-Length': st.size,
                'Accept-Ranges': 'bytes'
            }));
        }
        if (req.method === 'HEAD') return res.end();
        var stream = fs.createReadStream(abs, { start: start, end: end });
        stream.pipe(res);
        res.on('close', function () { stream.destroy(); });
    });
}

// ---- live HLS session for AVPlay (it cannot open endless chunked MP4) ----
var hls = { proc: null, dir: path.join(require('os').tmpdir(), 'sd-fix-hls') };

function startHlsFix(input, t, cb) {
    if (hls.proc) { try { hls.proc.kill('SIGKILL'); } catch (e) {} hls.proc = null; }
    try {
        fs.rmSync(hls.dir, { recursive: true, force: true });
        fs.mkdirSync(hls.dir, { recursive: true });
    } catch (e) { return cb(new Error('cannot prepare hls dir: ' + e.message)); }

    var playlist = path.join(hls.dir, 'index.m3u8');
    var args = ['-hide_banner', '-loglevel', 'error', '-nostdin'];
    if (t > 0.5) args.push('-ss', String(t));
    args.push('-i', input,
        '-map', '0:v:0?', '-map', '0:a:0?',
        // AC-3 is far cheaper to encode than 5.1 AAC, and every TV plays it
        '-c:v', 'copy', '-c:a', 'ac3', '-b:a', '640k', '-ac', '6', '-sn',
        // -copyts keeps segment PTS = true content time (so a seek to 40:00
        // reports 40:00, not 0), and -muxdelay/-muxpreload 0 drops the MPEG-TS
        // 1.4s initial offset - together they keep subtitles aligned
        '-copyts', '-muxdelay', '0', '-muxpreload', '0',
        '-f', 'hls', '-hls_time', '4', '-hls_list_size', '0',
        '-hls_segment_filename', path.join(hls.dir, 'seg%05d.ts'),
        playlist);
    console.log('[fix-hls] t=' + t + ' ' + input);
    var ff = spawn('ffmpeg', args);
    hls.proc = ff;
    ff.stderr.on('data', function (d) { console.error('[ffmpeg] ' + String(d).trim()); });

    var deadline = Date.now() + 15000;
    (function poll() {
        fs.readFile(playlist, 'utf8', function (err, text) {
            if (!err && text.indexOf('#EXTINF') !== -1) return cb(null);
            if (ff.exitCode !== null) return cb(new Error('ffmpeg exited early'));
            if (Date.now() > deadline) return cb(new Error('timed out preparing stream'));
            setTimeout(poll, 250);
        });
    })();
}

function handleFixHls(req, res, name) {
    if (!name || name.indexOf('..') !== -1 || name.indexOf('/') !== -1) {
        return sendJson(res, 403, { error: 'denied' });
    }
    var f = path.join(hls.dir, name);
    fs.stat(f, function (err, st) {
        if (err || !st.isFile()) return sendJson(res, 404, { error: 'not found' });
        res.writeHead(200, cors({
            'Content-Type': /\.m3u8$/.test(name) ? 'application/vnd.apple.mpegurl' : 'video/mp2t',
            'Content-Length': st.size,
            'Cache-Control': 'no-store'
        }));
        fs.createReadStream(f).pipe(res);
    });
}

// /fix: remux with audio converted to AAC. Accepts src=<url> (same-origin
// /raw urls are mapped back to the local file) or path=<rel>.
function handleFix(req, res, q) {
    if (!hasFfmpeg) return sendJson(res, 500, { error: 'ffmpeg is not installed on the server' });
    var input = null;
    if (q.path) {
        input = safePath(q.path);
    } else if (q.src) {
        // map /raw urls (ours or another server's on this device) to the local
        // file when it exists under ROOT; otherwise read the url over http
        var m = String(q.src).match(/\/raw\?path=([^&]+)/);
        if (m) {
            var local = safePath(decodeURIComponent(m[1]));
            if (local && fs.existsSync(local)) input = local;
        }
        if (!input && /^https?:\/\//i.test(q.src)) input = q.src;
    }
    if (!input) return sendJson(res, 400, { error: 'need path= or src=' });
    var t = Math.max(0, parseFloat(q.t) || 0);

    if (q.fmt === 'hls') {
        return startHlsFix(input, t, function (err) {
            if (err) return sendJson(res, 500, { error: err.message });
            sendJson(res, 200, { playlist: '/fixhls/index.m3u8' });
        });
    }

    // AAC 5.1 decodes on every Samsung TV and in browsers; ac3 available via &codec=ac3
    var acodec = q.codec === 'ac3' ? ['-c:a', 'ac3', '-b:a', '448k'] : ['-c:a', 'aac', '-b:a', '384k'];
    var args = ['-hide_banner', '-loglevel', 'error', '-nostdin'];
    if (t > 0.5) args.push('-ss', String(t));
    args.push('-i', input,
        '-map', '0:v:0?', '-map', '0:a:0?',
        '-c:v', 'copy');
    args = args.concat(acodec, ['-ac', '6', '-sn']);
    // preserve true content timestamps (seek-accurate subtitle sync)
    args = args.concat(['-copyts', '-muxdelay', '0', '-muxpreload', '0']);
    // fragmented MP4 streams without a known length and plays on AVPlay + browsers
    // (delay_moov: AC3 codec params are only known after the first packets)
    if (q.fmt === 'mkv') {
        args.push('-f', 'matroska', '-');
        res.writeHead(200, cors({ 'Content-Type': 'video/x-matroska' }));
    } else {
        args.push('-movflags', 'frag_keyframe+empty_moov+default_base_moof+delay_moov', '-f', 'mp4', '-');
        res.writeHead(200, cors({ 'Content-Type': 'video/mp4' }));
    }
    var ff = spawn('ffmpeg', args);
    console.log('[fix] t=' + t + ' ' + input);
    ff.stdout.pipe(res);
    ff.stderr.on('data', function (d) { console.error('[ffmpeg] ' + String(d).trim()); });
    ff.on('close', function () { res.end(); });
    ff.on('error', function () { try { res.end(); } catch (e) {} });
    req.on('close', function () { ff.kill('SIGKILL'); });
}

function osRequest(method, apiPath, key, body, cb, depth) {
    depth = depth || 0;
    var req = https.request({
        host: OS_API,
        path: apiPath.indexOf('/api/v1') === 0 ? apiPath : '/api/v1' + apiPath,
        method: method,
        headers: {
            'Api-Key': key || '',
            'User-Agent': UA,
            'Content-Type': 'application/json',
            'Accept': 'application/json'
        }
    }, function (r) {
        // the API 301s to its canonical (alphabetical) query-param order
        if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location && depth < 3) {
            r.resume();
            return osRequest(method, r.headers.location, key, body, cb, depth + 1);
        }
        var chunks = [];
        r.on('data', function (c) { chunks.push(c); });
        r.on('end', function () { cb(null, r.statusCode, Buffer.concat(chunks).toString('utf8')); });
    });
    req.on('error', function (e) { cb(e); });
    if (body) req.write(JSON.stringify(body));
    req.end();
}

function fetchText(rawUrl, cb, depth) {
    depth = depth || 0;
    if (depth > 4) return cb(new Error('too many redirects'));
    var u = url.parse(rawUrl);
    var mod = u.protocol === 'http:' ? http : https;
    mod.get({ host: u.hostname, port: u.port, path: u.path, headers: { 'User-Agent': UA } }, function (r) {
        if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location) {
            r.resume();
            return fetchText(r.headers.location, cb, depth + 1);
        }
        var chunks = [];
        r.on('data', function (c) { chunks.push(c); });
        r.on('end', function () { cb(null, Buffer.concat(chunks).toString('utf8')); });
    }).on('error', cb);
}

var server = http.createServer(function (req, res) {
    var parsed = url.parse(req.url, true);
    var q = parsed.query || {};
    var p = parsed.pathname;

    if (req.method === 'OPTIONS') {
        res.writeHead(204, cors());
        return res.end();
    }
    if (p === '/ping') return sendJson(res, 200, { ok: true, name: 'streamdeck-phone-server', ffmpeg: hasFfmpeg });
    if (p === '/api/list') return handleList(res, q);
    if (p === '/raw') return handleRaw(req, res, q);
    if (p === '/fix') return handleFix(req, res, q);
    if (p.indexOf('/fixhls/') === 0) return handleFixHls(req, res, p.slice('/fixhls/'.length));
    if (p === '/os/search') {
        // params in alphabetical order - the API 301s otherwise
        var sp = '/subtitles?languages=' + encodeURIComponent(q.languages || 'en') +
                 '&query=' + encodeURIComponent(q.query || '');
        return osRequest('GET', sp, q.key, null, function (err, code, body) {
            if (err) return sendJson(res, 502, { error: String(err) });
            res.writeHead(code, cors({ 'Content-Type': 'application/json' }));
            res.end(body);
        });
    }
    if (p === '/os/download') {
        return osRequest('POST', '/download', q.key, { file_id: parseInt(q.file_id, 10) },
            function (err, code, body) {
                if (err) return sendJson(res, 502, { error: String(err) });
                var link;
                try { link = JSON.parse(body).link; } catch (e) {}
                if (code >= 300 || !link) {
                    res.writeHead(code >= 300 ? code : 502, cors({ 'Content-Type': 'application/json' }));
                    return res.end(body);
                }
                fetchText(link, function (err2, text) {
                    if (err2) return sendJson(res, 502, { error: String(err2) });
                    res.writeHead(200, cors({ 'Content-Type': 'text/plain; charset=utf-8' }));
                    res.end(text);
                });
            });
    }
    sendJson(res, 404, { error: 'unknown endpoint' });
});

server.listen(PORT, function () {
    console.log('StreamDeck phone server on port ' + PORT + ', serving ' + ROOT);
    console.log('Connect the TV app to this device\'s IP, port ' + PORT + '.');
});
