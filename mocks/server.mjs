// Development only. The same stateless server runs once for each service.
import { createServer } from "node:http";

const server = createServer(async (req, res) => {
  const [path, query = ""] = req.url.split(/\?(.*)/s);
  const chunks = [];
  let size = 0;
  try {
    for await (const chunk of req) {
      size += chunk.length;
      if (size > 1048576) return res.writeHead(413).end();
      chunks.push(chunk);
    }
  } catch {
    return res.destroy();
  }
  if (path === "/delay") await new Promise(resolve => setTimeout(resolve, 6000));
  res.setHeader("Content-Type", "application/json");
  if (path === "/echo" && ["POST", "PUT", "PATCH"].includes(req.method)) {
    if (req.headers["content-type"]?.split(";")[0] !== "application/json")
      res.setHeader("Content-Type", "application/octet-stream");
    return res.end(Buffer.concat(chunks));
  }
  if (path === "/error/404") res.statusCode = 404;
  if (path === "/error/500") res.statusCode = 500;
  res.end(JSON.stringify({ service: process.env.SERVICE, method: req.method, path, query }));
});
server.requestTimeout = 15000;
server.maxConnections = 64;
server.listen(8080, "0.0.0.0");
