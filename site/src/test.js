/** node test.js: the site is up to date, stands alone, and its links lead somewhere. */
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { ADDRESS } from './content.js';
import { countElements, paint } from '../site/paint.js';

const site = new URL('../site/', import.meta.url);
const page = readFileSync(new URL('index.html', site), 'utf8');

test('every example is what the converter gives now', () => {
  execFileSync(process.execPath, [fileURLToPath(new URL('build.js', import.meta.url)), '--check'], { stdio: 'pipe' });
});

test('nothing loads from another site', () => {
  for (const [tag, address] of page.matchAll(/<(?:link(?! rel="canonical")|script|img|iframe|source)\b[^>]*?(?:href|src)="([^"]*)"[^>]*>/g)) {
    assert.ok(!/^(?:[a-z]+:|\/)/.test(address), tag);
    assert.ok(existsSync(new URL(address, site)), `${address} is missing`);
  }
  const css = readFileSync(new URL('style.css', site), 'utf8');
  for (const [, address] of css.matchAll(/url\(([^)]*)\)/g)) assert.ok(existsSync(new URL(address, site)), address);
  for (const name of readdirSync(site).filter((file) => file.endsWith('.js'))) {
    assert.doesNotMatch(readFileSync(new URL(name, site), 'utf8'), /\b(?:fetch|XMLHttpRequest|WebSocket|sendBeacon)\s*\(/, name);
  }
});

test('a shared link has its picture, and whole addresses', () => {
  const tag = (name) => page.match(new RegExp(`<meta (?:property|name)="${name}" content="([^"]*)">`))?.[1];
  assert.match(ADDRESS, /^https:\/\/.*\/$/);
  assert.equal(tag('og:url'), ADDRESS);
  for (const name of ['og:title', 'og:description', 'og:type', 'og:image:alt', 'twitter:title', 'twitter:image:alt']) assert.ok(tag(name), name);
  assert.equal(tag('twitter:card'), 'summary_large_image');
  assert.equal(tag('twitter:image'), tag('og:image'));
  assert.ok(tag('og:image').startsWith(ADDRESS));
  const pictures = [[tag('og:image').slice(ADDRESS.length), 'banner.filled.html', 1200, 630], ['apple-touch-icon.png', 'icon.html', 180, 180]];
  for (const [name, source, width, height] of pictures) {
    const png = readFileSync(new URL(name, site));
    assert.deepEqual([png.readUInt32BE(16), png.readUInt32BE(20)], [width, height], name);
    assert.ok(png.length < 600_000, `${name} is too big for WhatsApp`);
    const hash = createHash('sha256').update(readFileSync(new URL(source, import.meta.url))).digest('hex');
    assert.ok(png.includes(hash), `${name} is out of date: run python3 banner.py`);
  }
  assert.equal(tag('og:image:width'), '1200');
  assert.equal(tag('og:image:height'), '630');
});

test('ids are used once and links find them', () => {
  const ids = [...page.matchAll(/\sid="([^"]*)"/g)].map(([, id]) => id);
  assert.deepEqual(ids.filter((id, i) => ids.indexOf(id) !== i), []);
  for (const [, id] of page.matchAll(/(?:href="#|aria-labelledby="|for="|data-open=")([^"]*)"/g)) assert.ok(ids.includes(id), id);
  for (const [, file] of page.matchAll(/<a href="([^"#][^":]*)"/g)) assert.ok(existsSync(new URL(file, site)), file);
});

test('painting changes no character', () => {
  const plain = (html) => html.replace(/<[^>]*>/g, '').replace(/&(lt|gt|quot|amp);/g, (_, name) => ({ lt: '<', gt: '>', quot: '"', amp: '&' })[name]);
  const documents = {
    xml: ['<a b="1">x &amp; y<c/></a>', '<!DOCTYPE a [<!ENTITY b "<c>">]><a>&b;</a>', '<a <b', '</a></b>', '<', '&', '<a b=\'', '<![CDATA[x', ''],
    xon: ['a b="1" [ "x" c ]', '<!DOCTYPE a [ <!ENTITY b "<c>"> %p; ]> a [ &b; ]', '<!DOCTYPE a [ <!ELEMENT', 'a [ &b ]', 'a [ ] ] ]', '"', '# x', '/* x', '/* "a [ *\\/ b */ a', 'a // b [ "\r\nc', '//', '/', 'a/b', '<?a', '<?a [ "b?> c', 'a < b', '% %a', '= =', 'a [ "\\', ''],
  };
  for (const [language, texts] of Object.entries(documents)) {
    for (const text of texts) {
      for (const match of [false, true]) {
        const html = paint(text, language, { match });
        assert.equal(plain(html), text);
        assert.equal(html.split('<span').length, html.split('</span').length, text);
      }
    }
  }
  assert.equal(countElements('a [ /* b [ c */ d // e ]\n ]', 'xon'), 2);
  assert.equal(countElements('<?xml version="1.0"?>a [ <?p b [ c ?> d ]', 'xon'), 2);
  assert.equal(countElements('<!DOCTYPE a SYSTEM "a" [ <!ELEMENT a (b)> <!-- d [ --> <!ATTLIST a c ID #IMPLIED> ]> a [ b "t" b ]', 'xon'), 3);
});
