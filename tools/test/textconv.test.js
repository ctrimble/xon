import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { shown } from '../src/textconv.js';

const bytes = (s) => Buffer.from(s, 'utf8');

test('shows XML as XON, without what only indents it', () => {
  assert.equal(shown(bytes('<a>\n  <b x="1"/>\n</a>')), 'a [\n  b x="1"\n]\n');
  assert.equal(shown(bytes('<a>\n  <b/>\n</a>'), { exact: true }), 'a [ "\\n  "\n  b "\\n"\n]\n');
  assert.equal(shown(Buffer.from('\ufeff<a>é</a>', 'utf16le')), '!document encoding="UTF-16"\na [ "é" ]\n');
});

test('keeps blank lines in the XML, as one each', () => {
  assert.equal(shown(bytes('<a>\n\n  <b/>\n\n\n  <c/>\n  <d/>\n\n</a>')), 'a [\n  b\n\n  c\n  d\n]\n');
});

test('shows a file that is not well-formed as it is, with the reason', () => {
  const xml = '<a>\n<b></a>\n';
  const result = shown(bytes(xml));
  assert.match(result, /^This XML is not well-formed.*line 2, column/);
  assert.ok(result.endsWith(xml));
  assert.equal(shown(bytes('')), '');
  assert.match(shown(Buffer.from([0x3c, 0x61, 0xff, 0x3e])), /<a\ufffd>/);
});

// Some setups wrap git so that it runs no programs of a repository. GIT names another.
const GIT = process.env.GIT ?? 'git';
const README = readFileSync(new URL('../README.md', import.meta.url), 'utf8');

test('git diff shows it with the lines from the README', (t) => {
  const folder = mkdtempSync(join(tmpdir(), 'xon-git-'));
  const git = (...args) => execFileSync(GIT, args, {
    cwd: folder, encoding: 'utf8', env: { ...process.env, GIT_CONFIG_GLOBAL: join(folder, 'config'), HOME: folder },
  });
  git('init', '-q');
  const tool = fileURLToPath(new URL('../bin/xon-textconv.js', import.meta.url));
  const lines = README.split('\n').filter((l) => l.startsWith('git config --global diff.'));
  assert.equal(lines.length, 3);
  for (const line of lines) {
    execFileSync('sh', ['-c', line.replace(/^git/, '"$GIT"').replace('/path/to/xon-textconv.cjs', tool)],
      { cwd: folder, env: { ...process.env, GIT, GIT_CONFIG_GLOBAL: join(folder, 'config') } });
  }
  writeFileSync(join(folder, '.gitattributes'), '*.xml diff=xml-as-xon\n*.xon diff=xon\n');
  const books = (author, indent) => `<list>\n${indent}<book id="dune">\n${indent}<title>Dune</title>\n`
    + `${indent}<a/><b/><c/><d/>\n${indent}<author>${author}</author>\n${indent}</book>\n</list>\n`;
  writeFileSync(join(folder, 'a.xml'), books('Frank', '  '));
  writeFileSync(join(folder, 'bad.xml'), '<a>\n<b></a>\n');
  git('add', '.');
  writeFileSync(join(folder, 'a.xml'), books('F.', '\t'));
  writeFileSync(join(folder, 'bad.xml'), '<a>\n<c></a>\n');
  const diff = git('diff', '--no-color', '--unified=0');
  if (diff.includes('</author>') && !process.env.GIT) {
    t.skip('this git runs no programs');
    return;
  }
  assert.match(diff, /@@ book id="dune" \[\n-    author \[ "Frank" \]\n\+    author \[ "F\." \]\n/);
  assert.match(diff, /\n-<b><\/a>\n\+<c><\/a>\n/);
});
