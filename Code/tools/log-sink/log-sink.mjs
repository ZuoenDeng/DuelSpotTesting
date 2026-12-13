/**
 * 本地日志接收器：网页把日志 POST 到 http://127.0.0.1:8098/log，
 * 追加写入文件，方便 agent 直接读取排查。
 *
 * 运行：node log-sink.mjs [输出文件路径]
 */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const outFile = process.argv[2] ?? path.join(process.cwd(), '..', '..', '.tmp', 'logs', 'web-log.txt');
fs.mkdirSync(path.dirname(outFile), { recursive: true });
fs.writeFileSync(outFile, `===== 日志会话开始 ${new Date().toISOString()} =====\n`);

const server = http.createServer((req, res) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Headers', '*');
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');

  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    res.end();
    return;
  }
  if (req.url === '/log' && req.method === 'POST') {
    let body = '';
    req.on('data', (chunk) => {
      body += chunk;
      if (body.length > 1_000_000) req.destroy();
    });
    req.on('end', () => {
      if (body.trim()) fs.appendFileSync(outFile, body.trimEnd() + '\n');
      res.writeHead(200);
      res.end('ok');
    });
    return;
  }
  if (req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('ok');
    return;
  }
  res.writeHead(404);
  res.end();
});

server.listen(8098, '127.0.0.1', () => {
  console.log(`日志接收器已启动：http://127.0.0.1:8098/log -> ${outFile}`);
});
