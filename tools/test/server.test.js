import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { readFileSync } from 'node:fs';
import { Client, edited } from './client.js';

const URI = 'untitled:one.xon';
const STYLESHEET = readFileSync(new URL('../../java/samples/reading-list.xsl.xon', import.meta.url), 'utf8');
let client;
let capabilities;

before(async () => {
  client = new Client();
  ({ capabilities } = await client.start({
    workspace: { workspaceEdit: { documentChanges: true, changeAnnotationSupport: {} } },
  }));
});
after(async () => assert.equal(await client.stop(), 0));

const at = (text, mark) => {
  const offset = text.indexOf(mark);
  assert.ok(offset >= 0, mark);
  const before = text.slice(0, offset).split('\n');
  return { line: before.length - 1, character: before.at(-1).length };
};
const ask = (method, params = {}, uri = URI) =>
  client.request(`textDocument/${method}`, { textDocument: { uri }, ...params });

test('says what it can do', () => {
  assert.equal(capabilities.documentFormattingProvider, true);
  assert.equal(capabilities.renameProvider.prepareProvider, true);
});

test('gives every mistake, with the place of each, and none for a good file', async () => {
  assert.deepEqual(await client.open(URI, STYLESHEET), []);
  const found = await client.change(URI, 'a [\n  b x=1\n  c [ "one" ]\n  q:d\n]\n', 2);
  assert.deepEqual(found.map((d) => [d.severity, d.range.start, d.message]), [
    [1, { line: 1, character: 4 }, "expected text in double quotes but found '1'"],
    [1, { line: 3, character: 2 }, "the prefix 'q' is not declared"],
  ]);
});

test('tells the rule of a warning, and what it is about', async () => {
  const [found] = await client.open('untitled:w.xon', 'ul [\n  li\n    em\n]\n');
  assert.equal(found.code, 'misleading-indent');
  assert.equal(found.severity, 2);
  assert.equal(found.relatedInformation[0].location.range.start.line, 1);
});

test('formats, with one edit for just what differs', async () => {
  const text = 'a  [\n    b   x="1"  \n "t"\n]\n';
  await client.open(URI, text);
  const edits = await ask('formatting', { options: { tabSize: 4, insertSpaces: true } });
  assert.equal(edits.length, 1);
  assert.equal(edited(text, edits), 'a [\n    b x="1"\n    "t"\n]\n');
  await client.open(URI, edited(text, edits));
  assert.deepEqual(await ask('formatting'), []);
});

test('formatting keeps blank lines between nodes, as one each', async () => {
  const text = '\n/* top */\n\n\na [\n\n  b\n\n\n\n  c   x="1"\n  d\n\n]\n\n';
  await client.open(URI, text);
  const edits = await ask('formatting');
  assert.equal(edited(text, edits), '/* top */\n\na [\n  b\n\n  c x="1"\n  d\n]\n');
  await client.open(URI, edited(text, edits));
  assert.deepEqual(await ask('formatting'), []);
});

test('formatting twice changes nothing, even where only text is left on lines of its own', async () => {
  await client.open(URI, 'a [ "t"\n      br\n"u" ]');
  const once = edited('a [ "t"\n      br\n"u" ]', await ask('formatting'));
  assert.equal(once, 'a [ "t" br\n      "u"\n]\n');
  await client.open(URI, once);
  assert.deepEqual(await ask('formatting'), []);
});

test('a lone carriage return ends a line too, and is no indentation', async () => {
  // A new line in the result follows the file, so this looks only at what a second format does.
  for (const text of ['a [\n\rb c ]', 'a [\r  b\r  c\r]\r', 'a [\r\n  b\r\r  c\n\r ]']) {
    await client.open(URI, text);
    const once = edited(text, await ask('formatting'));
    await client.open(URI, once);
    assert.equal(edited(once, await ask('formatting')), once, JSON.stringify(text));
  }
});

test('leaves a broken file as it is', async () => {
  await client.open(URI, 'a [\n b');
  assert.deepEqual(await ask('formatting'), []);
});

test('keeps CRLF', async () => {
  const text = 'a [\r\n b   \r\n]\r\n';
  await client.open(URI, text);
  const result = edited(text, await ask('formatting'));
  assert.equal(result, 'a [\r\n b\r\n]\r\n');
});

test('keeps the spacing between nodes if asked to', async () => {
  const text = 'a [\n\n  b   x="1"\n\n  c\n]\n';
  await client.open(URI, text);
  client.notify('workspace/didChangeConfiguration', { settings: { xon: { format: { spacing: 'keep' } } } });
  assert.equal(edited(text, await ask('formatting')), 'a [\n\n  b x="1"\n\n  c\n]\n');
  client.notify('workspace/didChangeConfiguration', { settings: { xon: { format: { spacing: 'standard' } } } });
  assert.equal(edited(text, await ask('formatting')), 'a [\n  b x="1"\n\n  c\n]\n');
});

test('outlines the elements', async () => {
  await client.open(URI, STYLESHEET);
  const [root] = await ask('documentSymbol');
  assert.equal(root.name, 'xsl:stylesheet');
  assert.deepEqual(root.children.map((c) => [c.name, c.detail]), [
    ['xsl:output', ''], ['xsl:template', '/list'], ['xsl:template', 'note'], ['xsl:template', 'em'],
  ]);
});

test('folds blocks, and leaves the closing line', async () => {
  await client.open(URI, 'a [\n  b [\n    c\n  ]\n  /* one\ntwo */\n]\n');
  assert.deepEqual(await ask('foldingRange'), [
    { startLine: 0, endLine: 5 }, { startLine: 1, endLine: 2 },
    { startLine: 4, endLine: 5, kind: 'comment' },
  ]);
});

test('folds comments that follow each other as one', async () => {
  await client.open(URI, '// one\n// two\n// three\na [\n  // four\n  b // five\n  // six\n]\n');
  assert.deepEqual(await ask('foldingRange'), [
    { startLine: 0, endLine: 2, kind: 'comment' }, { startLine: 3, endLine: 6 },
  ]);
});

test('offers to rewrite comments from before version 0.4', async () => {
  const text = 'a [\n  # " one "\n  b # "two */" c\n  # three\n]\n';
  await client.open(URI, text);
  const start = at(text, 'one');
  const [one, all, ...none] =
    await ask('codeAction', { range: { start, end: start }, context: { diagnostics: [] } });
  assert.deepEqual(none, []);
  assert.equal(edited(text, one.edit.changes[URI]), text.replace('# " one "', '/* one */'));
  assert.equal(edited(text, all.edit.changes[URI]),
    'a [\n  /* one */\n  b /*two *\\/*/ c\n  /* three */\n]\n');
  const range = { start: at(text, 'b #'), end: at(text, 'b #') };
  assert.deepEqual(await ask('codeAction', { range, context: { diagnostics: [] } }), []);
});

test('offers to rewrite what version 0.5 changed, one by one or all at once', async () => {
  const text = '!document version="1.0"\n!doctype a [ !element a "ANY" &%p ]\n# "why"\na [ ?php "echo \\"x\\"; " ?q &e ]\n';
  await client.open(URI, text);
  const start = { line: 0, character: 4 };
  const [one, all, ...none] =
    await ask('codeAction', { range: { start, end: start }, context: { diagnostics: [] } });
  assert.deepEqual(none, []);
  assert.equal(one.title, 'Write it as <?xml …?>');
  assert.equal(edited(text, one.edit.changes[URI]), text.replace('!document version="1.0"', '<?xml version="1.0"?>'));
  assert.equal(edited(text, all.edit.changes[URI]),
    '<?xml version="1.0"?>\n<!DOCTYPE a [ <!ELEMENT a ANY> %p; ]>\n/*why*/\na [ <?php echo "x"; ?> <?q?> &e; ]\n');
});

test('the comment key puts lines in a comment and takes them out again', async () => {
  const toggled = async (text, from, to = from) => {
    await client.open(URI, text);
    const range = { start: at(text, from), end: at(text, to) };
    return edited(text, [await client.request('xon/toggleComment', { textDocument: { uri: URI }, range })]);
  };
  const text = 'a [\n  b x="*/" /* one *\\/ */ [ c ] // two\n  d\n  e\n]\n';
  const line = await toggled(text, 'x=');
  assert.equal(line, 'a [\n  /* b x="*\\/" /* one *\\\\/ *\\/ [ c ] // two */\n  d\n  e\n]\n');
  assert.deepEqual((await client.open(URI, line)).map((d) => d.message), []);
  assert.equal(await toggled(line, 'b x'), text);
  const lines = await toggled(text, 'd\n', ']\n');
  assert.equal(lines, text.replace('d\n  e', '/* d\n  e */'));
  assert.equal(await toggled(lines, 'e */\n]'), text, 'from any of its lines');
  assert.equal(await toggled('a [\n  // b\n  //c\n]', '//', '//c'), 'a [\n  b\n  c\n]');
  assert.equal(await toggled('a [\n\n]', '\n]'), 'a [\n/*  */\n]');
});

test('completes element names that the file uses, those of the same parent first', async () => {
  const text = 'list xmlns:p="u" [\n  book [ title [ "A" ] ]\n  p:note\n  bo\n  q:x\n]\n';
  await client.open(URI, text);
  const position = at(text, 'bo\n');
  const names = (await ask('completion', { position: { ...position, character: position.character + 2 } }));
  assert.deepEqual(names.map((n) => n.label), ['book', 'p:note', 'list', 'title']);
  assert.deepEqual(names[0].textEdit.range, {
    start: position, end: { ...position, character: position.character + 2 },
  });
  assert.deepEqual(await ask('completion', { position: at(text, 'A"') }), [], 'not in text');
  assert.deepEqual(await ask('completion', { position: at(text, 'u" [') }), [], 'not in a value');
  await client.open(URI, 'a [ // b\n]');
  assert.deepEqual(await ask('completion', { position: { line: 0, character: 8 } }), [], 'not in a comment');
});

test('renames a prefix, and marks what may not be one', async () => {
  const text = 'a xmlns:p="u" [\n  p:b p:c="1" select="p:b/@x" [ "p: is a prefix" ]\n  p:d xmlns:p="v"\n]\n';
  await client.open(URI, text);
  const position = at(text, 'p:b');
  assert.equal((await ask('prepareRename', { position })).placeholder, 'p');
  const { documentChanges: [{ edits }], changeAnnotations } =
    await ask('rename', { position, newName: 'new' });
  assert.equal(edited(text, edits), text.replace('xmlns:p="u"', 'xmlns:new="u"')
    .replace('p:b p:c', 'new:b new:c').replace('"p:b', '"new:b'));
  assert.deepEqual(edits.filter((e) => e.annotationId).map((e) => e.range.start), [at(text, 'p:b/')]);
  assert.equal(changeAnnotations.value.needsConfirmation, true);
});

test('refuses a rename that would change the meaning', async () => {
  const text = 'a xmlns:p="u" xmlns:q="v" [ p:b q:c ]\n';
  await client.open(URI, text);
  const position = at(text, 'p:b');
  await assert.rejects(ask('rename', { position, newName: 'q' }), /already stands for v/);
  await assert.rejects(ask('rename', { position, newName: '1x' }), /can't be a prefix/);
  await assert.rejects(ask('prepareRename', { position: at(text, 'b q') }), /Only a namespace prefix/);
});

test('reads the settings that the command line reads', async () => {
  const folder = mkdtempSync(join(tmpdir(), 'xon-'));
  const uri = pathToFileURL(join(folder, 'a.xon')).href;
  const text = 'a xmlns:p="u"\n';
  assert.equal((await client.open(uri, text))[0].severity, 2);
  const again = client.next('textDocument/publishDiagnostics', (p) => p.uri === uri);
  writeFileSync(join(folder, '.xonlint.json'), '{ "rules": { "unused-prefix": "off" } }');
  client.notify('workspace/didChangeWatchedFiles', { changes: [] });
  assert.deepEqual((await again).diagnostics, []);
  const complaint = client.next('window/showMessage');
  writeFileSync(join(folder, '.xonlint.json'), '{ "rules": { "unused": "off" } }');
  client.notify('workspace/didChangeWatchedFiles', { changes: [] });
  assert.match((await complaint).message, /there is no rule 'unused'/);
});

test('answers everything about a file that is cut off anywhere', async () => {
  const uri = 'untitled:cut.xon';
  const everything = readFileSync(new URL('../../java/samples/everything.xon', import.meta.url), 'utf8');
  await client.open(uri, '');
  const waiting = [];
  for (let end = 0, version = 2; end <= everything.length; end++, version++) {
    const text = everything.slice(0, end);
    client.notify('textDocument/didChange', { textDocument: { uri, version }, contentChanges: [{ text }] });
    const lines = text.split('\n');
    const position = { line: lines.length - 1, character: lines.at(-1).length };
    for (const [method, params] of [['documentSymbol'], ['foldingRange'], ['formatting'], ['completion', { position }]]) {
      waiting.push(ask(method, params, uri));
    }
    waiting.push(ask('prepareRename', { position }, uri).catch((e) => assert.equal(e.code, -32803, e.message)));
  }
  await Promise.all(waiting);
});

test('takes messages in pieces, and refuses what it does not know', async () => {
  await client.open(URI, 'é [ "😀" ]\n');
  assert.equal((await client.request('textDocument/documentSymbol', { textDocument: { uri: URI } }, true))[0].name, 'é');
  await assert.rejects(client.request('textDocument/hover', {}), { code: -32601 });
  await assert.rejects(ask('formatting', {}, 'untitled:never-opened.xon'), { code: -32602 });
});
