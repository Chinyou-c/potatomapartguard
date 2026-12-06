'use strict';

const http = require('node:http');
const { readFile } = require('node:fs/promises');
const { timingSafeEqual } = require('node:crypto');

const maxJson = 2 * 1024 * 1024;
const maxImage = 4 * 1024 * 1024;
const idPattern = /^[1-9][0-9]{0,9}$/;
const imageRoute = /^\/api\/gallery\/([1-9][0-9]{0,9})\/(thumbnail|image)$/;

function createGallery({backend, backendSecret, gallerySecretFile, json, error}) {
  async function authorized(request) {
    const value = request.headers.authorization;
    if (typeof value !== 'string' || !/^Bearer [A-Za-z0-9_-]{43}$/.test(value)) return false;
    const secret = (await readFile(gallerySecretFile, 'utf8').catch(() => '')).trim();
    return /^[A-Za-z0-9_-]{43}$/.test(secret) &&
      timingSafeEqual(Buffer.from(value.slice(7)), Buffer.from(secret));
  }

  function review(path, limit) {
    return new Promise((resolve, reject) => {
      const request = http.get({...backend, path, headers: {Authorization:'Bearer ' + backendSecret()},
        signal: AbortSignal.timeout(8000)}, upstream => {
        upstream.once('error', reject);
        if (upstream.statusCode !== 200) {
          upstream.resume();
          return resolve({status:upstream.statusCode});
        }
        const chunks = [];
        let size = 0;
        upstream.on('data', chunk => {
          size += chunk.length;
          if (size > limit) {
            upstream.destroy();
            return resolve({status:413});
          }
          chunks.push(chunk);
        });
        upstream.once('end', () => resolve({status:200, body:Buffer.concat(chunks, size),
          type:upstream.headers['content-type']}));
      });
      request.once('error', reject);
    });
  }

  async function reviewJson(path) {
    const reply = await review(path, maxJson);
    if (reply.status === 404) return null;
    if (reply.status !== 200) throw new Error('review service unavailable');
    return JSON.parse(reply.body.toString('utf8'));
  }

  return async (request, response, path) => {
    if (!await authorized(request)) return error(response, 404, '未找到该接口。');
    if (request.method !== 'GET') return error(response, 405, '请求方法不受支持。', {Allow:'GET'});
    try {
      if (path === '/api/gallery') {
        const entries = await reviewJson('/api/applications?status=approved');
        const works = entries.filter(entry => entry.status === 'approved' && idPattern.test(String(entry.id)))
          .map(entry => ({
            id:entry.id, title:entry.display_name ?? null, author:entry.applicant_name,
            approvedAt:entry.reviewed_at || entry.applied_at, hasPreview:entry.preview?.state === 'ready',
          }));
        return json(response, 200, {works});
      }
      const match = path.match(imageRoute);
      if (!match) return error(response, 404, '未找到该接口。');
      const [, id, variant] = match;
      const entry = await reviewJson('/api/applications/' + id);
      if (entry?.status !== 'approved' || entry.preview?.state !== 'ready') {
        return error(response, 404, '作品预览不可用。');
      }
      const image = await review('/api/applications/' + id + '/' + (variant === 'thumbnail' ? 'thumb' : 'image'), maxImage);
      if (image.status === 404 || image.status === 413) return error(response, image.status, '作品预览不可用。');
      if (image.status !== 200 || image.type !== 'image/png') throw new Error('review image unavailable');
      response.writeHead(200, {'Content-Type':'image/png', 'Content-Length':image.body.length});
      return response.end(image.body);
    } catch {
      return error(response, 502, '地图画公示数据暂时无法读取。');
    }
  };
}

module.exports = { createGallery };
