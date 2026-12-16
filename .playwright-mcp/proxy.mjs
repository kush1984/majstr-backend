import http from 'node:http';
http.createServer((req, res) => {
  const headers = { ...req.headers }; delete headers.origin; headers.host = '127.0.0.1:8080';
  const p = http.request({ host: '127.0.0.1', port: 8080, path: req.url, method: req.method, headers }, r => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  p.on('error', e => { res.writeHead(502); res.end(String(e)); });
  req.pipe(p);
}).listen(8091);
