#!/usr/bin/env node
/* 封面设计 · 本地服务
   提供静态页面 + 自动抠图接口（macOS Vision）。
   用法：node server.js    然后打开 http://localhost:5173/
   （也可以直接双击 index.html，页面会自动探测本服务） */

const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { execFile, execFileSync } = require('node:child_process');

const ROOT = __dirname;
const PORT = Number(process.env.PORT || 5173);
const BIN = path.join(ROOT, '.bin', 'cutout');
const SRC = path.join(ROOT, 'cutout.swift');
const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type'
};
const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.md': 'text/markdown; charset=utf-8',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp'
};

function ensureBinary() {
  if (fs.existsSync(BIN)) return true;
  if (process.platform !== 'darwin' || !fs.existsSync(SRC)) return false;
  try {
    fs.mkdirSync(path.dirname(BIN), { recursive: true });
    console.log('首次启动：正在编译 cutout.swift …');
    execFileSync('swiftc', ['-O', SRC, '-o', BIN], { stdio: 'inherit' });
    return fs.existsSync(BIN);
  } catch (e) {
    console.error('编译 cutout 失败：', e.message);
    return false;
  }
}

const CUTOUT_OK = ensureBinary();

function sendJSON(res, status, obj) {
  const body = Buffer.from(JSON.stringify(obj));
  res.writeHead(status, {
    ...CORS,
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length
  });
  res.end(body);
}

function serveStatic(req, res, pathname) {
  let p = decodeURIComponent(pathname);
  if (p === '/') p = '/index.html';
  const file = path.join(ROOT, path.normalize(p));
  if (!file.startsWith(ROOT + path.sep) && file !== ROOT) {
    res.writeHead(403, CORS);
    res.end('forbidden');
    return;
  }
  fs.stat(file, (err, st) => {
    if (err || !st.isFile()) {
      res.writeHead(404, { ...CORS, 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('not found');
      return;
    }
    const type = MIME[path.extname(file).toLowerCase()] || 'application/octet-stream';
    res.writeHead(200, { ...CORS, 'Content-Type': type, 'Content-Length': st.size, 'Cache-Control': 'no-store' });
    fs.createReadStream(file).pipe(res);
  });
}

function handleCutout(req, res) {
  if (!CUTOUT_OK) {
    sendJSON(res, 501, { error: 'cutout_unavailable', detail: '需要 macOS 与 swiftc' });
    return;
  }
  const chunks = [];
  let size = 0;
  let aborted = false;
  req.on('data', (c) => {
    if (aborted) return;
    size += c.length;
    if (size > 25 * 1024 * 1024) {
      aborted = true;
      sendJSON(res, 413, { error: 'too_large', detail: '图片超过 25MB' });
      req.resume();
      return;
    }
    chunks.push(c);
  });
  req.on('end', () => {
    if (aborted) return;
    const tag = Date.now() + '-' + Math.random().toString(36).slice(2);
    const tmpIn = path.join(os.tmpdir(), 'cover-in-' + tag);
    const tmpOut = tmpIn + '.png';
    fs.writeFile(tmpIn, Buffer.concat(chunks), (err) => {
      if (err) {
        sendJSON(res, 500, { error: 'write_failed', detail: err.message });
        return;
      }
      execFile(BIN, [tmpIn, tmpOut], { timeout: 60000 }, (e2, stdout, stderr) => {
        const cleanup = () => {
          fs.rm(tmpIn, { force: true }, () => {});
          fs.rm(tmpOut, { force: true }, () => {});
        };
        if (e2) {
          cleanup();
          const detail = (stderr && stderr.toString().trim()) || e2.message;
          sendJSON(res, 422, { error: 'cutout_failed', detail });
          return;
        }
        fs.readFile(tmpOut, (e3, outBuf) => {
          cleanup();
          if (e3) {
            sendJSON(res, 500, { error: 'read_failed', detail: e3.message });
            return;
          }
          res.writeHead(200, { ...CORS, 'Content-Type': 'image/png', 'Content-Length': outBuf.length });
          res.end(outBuf);
        });
      });
    });
  });
}

const server = http.createServer((req, res) => {
  if (req.method === 'OPTIONS') {
    res.writeHead(204, CORS);
    res.end();
    return;
  }
  const url = new URL(req.url, 'http://localhost');
  if (url.pathname === '/api/health') {
    sendJSON(res, 200, { ok: true, cutout: CUTOUT_OK, platform: process.platform });
    return;
  }
  if (url.pathname === '/api/cutout') {
    if (req.method !== 'POST') {
      sendJSON(res, 405, { error: 'method_not_allowed' });
      return;
    }
    handleCutout(req, res);
    return;
  }
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.writeHead(405, CORS);
    res.end();
    return;
  }
  serveStatic(req, res, url.pathname);
});

server.listen(PORT, () => {
  console.log('');
  console.log('  封面设计  →  http://localhost:' + PORT + '/');
  console.log('  自动抠图  →  ' + (CUTOUT_OK ? '可用（macOS Vision）' : '不可用（需要 macOS + swiftc）'));
  console.log('');
});
