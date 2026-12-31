import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { parse, walk } from '../src/parse.js';

const require = createRequire(import.meta.url);
const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');

/** Colors a text with VS Code's own engine: for each line, [text, innermost scope] pairs. */
async function colored(text) {
  const { loadWASM, OnigScanner, OnigString } = require('vscode-oniguruma');
  const { INITIAL, parseRawGrammar, Registry } = require('vscode-textmate');
  colored.grammar ??= await (async () => {
    await loadWASM(readFileSync(require.resolve('vscode-oniguruma/release/onig.wasm')).buffer);
    const registry = new Registry({
      onigLib: Promise.resolve({
        createOnigScanner: (patterns) => new OnigScanner(patterns),
        createOnigString: (s) => new OnigString(s),
      }),
      loadGrammar: async () => parseRawGrammar(read('../editor/syntaxes/xon.tmLanguage.json'), 'xon.json'),
    });
    return registry.loadGrammar('source.xon');
  })();
  let state = INITIAL;
  return text.split('\n').map((line) => {
    const { tokens, ruleStack } = colored.grammar.tokenizeLine(line, state);
    state = ruleStack;
    return tokens.map((t) => ({ text: line.slice(t.startIndex, t.endIndex), start: t.startIndex, scopes: t.scopes }));
  });
}

const plainly = (lines) => lines.flat().filter((t) => t.text.trim() !== '')
  .map((t) => [t.text, t.scopes.at(-1).replace(/\.xon$/, '')]);

test('tells an attribute from an element', async () => {
  assert.deepEqual(plainly(await colored('p:a p:x="1" b [ c ]')), [
    ['p', 'entity.name.tag'], [':', 'punctuation.separator.namespace'], ['a', 'entity.name.tag'],
    ['p', 'entity.other.attribute-name'], [':', 'punctuation.separator.namespace'],
    ['x', 'entity.other.attribute-name'], ['=', 'punctuation.separator.key-value'],
    ['"', 'punctuation.definition.string.begin'], ['1', 'string.quoted.double.value'],
    ['"', 'punctuation.definition.string.end'], ['b', 'entity.name.tag'],
    ['[', 'punctuation.section.brackets.begin'], ['c', 'entity.name.tag'],
    [']', 'punctuation.section.brackets.end'],
  ]);
});

test('colors comments, instructions, references, escapes and mistakes', async () => {
  const text = '/* one [\ntwo \" x= *\\/ */ <?go x="1" [?> &ext; &no "\\n\\q" { %';
  const found = plainly(await colored(text));
  const of = (t) => found.find(([x]) => x === t)?.[1];
  assert.equal(of('two " x= '), 'comment.block');
  assert.equal(of('*\\/'), 'constant.character.escape');
  assert.equal(of('go'), 'keyword.other.instruction');
  assert.equal(of(' x="1" ['), 'string.unquoted.instruction');
  assert.equal(of('ext'), 'constant.character.entity');
  assert.equal(of('&no'), 'invalid.illegal.reference');
  assert.equal(of('\\n'), 'constant.character.escape');
  assert.equal(of('\\q'), 'invalid.illegal.escape');
  assert.equal(of('{'), 'invalid.illegal.character');
});

for (const sample of ['everything', 'pom', 'reading-list', 'reading-list.xsl']) {
  test(`agrees with the reader on every name in ${sample}.xon`, async () => {
    const text = read(`../../java/samples/${sample}.xon`);
    const lines = await colored(text);
    const tree = parse(text);
    const scopesAt = (offset) => {
      const { line, column } = tree.lines.at(offset);
      return lines[line].findLast((t) => t.start <= column).scopes.join(' ');
    };
    for (const node of walk(tree)) {
      if (node.kind === 'element') assert.match(scopesAt(node.name.end - 1), /entity\.name\.tag/);
      for (const a of node.attributes ?? []) {
        if (a.specified) assert.match(scopesAt(a.name.end - 1), /attribute-name/, a.name.text);
      }
      if (node.kind === 'text' && node.value) assert.match(scopesAt(node.start + 1), /string\.quoted/);
      if (node.kind === 'comment') assert.match(scopesAt(node.end - 2), /comment/);
    }
    assert.ok(!lines.flat().some((t) => t.scopes.some((s) => s.startsWith('invalid'))));
  });
}

test('colors the attributes of <?xml, and nothing after its end', async () => {
  const found = plainly(await colored('<?xml version="1.0"?>a <?xml-x y="1"?>'));
  assert.deepEqual(found.filter(([, scope]) => !scope.startsWith('punctuation')), [
    ['xml', 'keyword.other.instruction'], ['version', 'entity.other.attribute-name'],
    ['1.0', 'string.quoted.double.value'], ['a', 'entity.name.tag'],
    ['xml-x', 'keyword.other.instruction'], [' y="1"', 'string.unquoted.instruction'],
  ]);
});

test('colors a DOCTYPE as XML writes it', async () => {
  const found = plainly(await colored(`<!DOCTYPE p:a SYSTEM "a]>" [ // <!-- ]> -->
<!ELEMENT p:a (#PCDATA|b)*> <!ATTLIST b
 c (x|y) 'x&e;' ID CDATA #IMPLIED>
<!ENTITY % p "d%q;"> %p; <!NOTATION n PUBLIC "m"> !element ]> <!-- c --> <!ELEMENT b`));
  assert.deepEqual(found.filter(([, scope]) => !/^(?:punctuation|keyword\.operator)/.test(scope)), [
    ['DOCTYPE', 'keyword.other.declaration'], ['p:a', 'entity.name.tag'],
    ['SYSTEM', 'storage.modifier.dtd'], ['a]>', 'string.quoted.double.dtd'],
    ['/', 'invalid.illegal.character'], ['/', 'invalid.illegal.character'],
    [' ]> ', 'comment.block.xml'],
    ['ELEMENT', 'keyword.other.declaration'], ['p:a', 'entity.name.tag'],
    ['#PCDATA', 'storage.modifier.dtd'], ['b', 'entity.name.tag'],
    ['ATTLIST', 'keyword.other.declaration'], ['b', 'entity.name.tag'],
    ['c', 'entity.other.attribute-name'], ['x', 'constant.other.token'], ['y', 'constant.other.token'],
    ['x', 'string.quoted.single.dtd'], ['&e;', 'constant.character.entity'],
    ['ID', 'entity.other.attribute-name'], ['CDATA', 'storage.type.dtd'],
    ['#IMPLIED', 'storage.modifier.dtd'],
    ['ENTITY', 'keyword.other.declaration'], ['%', 'keyword.other.parameter'],
    ['p', 'entity.name.entity'], ['d', 'string.quoted.double.dtd'], ['q', 'constant.character.entity'],
    ['p', 'constant.character.entity'],
    ['NOTATION', 'keyword.other.declaration'], ['n', 'entity.name.notation'],
    ['PUBLIC', 'storage.modifier.dtd'], ['m', 'string.quoted.double.dtd'],
    ...[...'!element'].map((c) => [c, 'invalid.illegal.character']),
    ['<!--', 'invalid.illegal.comment'], [' c ', 'invalid.illegal.comment'],
    ['-->', 'invalid.illegal.comment'], ['<!ELEMENT', 'invalid.illegal.declaration'],
    ['b', 'entity.name.tag'],
  ]);
});

test('colors // to the end of the line, but not in text', async () => {
  const [first, second] = await colored('a [ "http://x" // why [ "\nb /* // */ c # ]');
  const scope = (line, text) => line.find((t) => t.text === text)?.scopes.at(-1);
  assert.equal(scope(first, 'http://x'), 'string.quoted.double.text.xon');
  assert.equal(scope(first, ' why [ "'), 'comment.line.double-slash.xon');
  assert.equal(scope(second, ' // '), 'comment.block.xon');
  assert.equal(scope(second, 'c'), 'entity.name.tag.xon');
  assert.equal(scope(second, '#'), 'invalid.illegal.character.xon');
});

test('the brackets, words and indentation of the language configuration', () => {
  const { comments, wordPattern, indentationRules: rules } =
    JSON.parse(read('../editor/language-configuration.json'));
  // With // here too, the comment key couldn't undo itself once saving has made it /* */.
  assert.deepEqual(comments, { blockComment: ['/*', '*/'] });
  const word = new RegExp(wordPattern.pattern, wordPattern.flags + 'g');
  assert.deepEqual('xsl:value-of select="a.b" été'.match(word), ['xsl:value-of', 'select', 'a.b', 'été']);
  const indents = new RegExp(rules.increaseIndentPattern);
  for (const line of ['a [', '  li x="]" [', 'em [ "x" ] b [ c', 'a [ "[" ', 'a [ b [', '] b [',
    'a [ // b ]', 'a [ /* ] */', 'a [ /* b', 'a x="//" [']) assert.match(line, indents);
  for (const line of ['a', 'a [ b ]', '"["', '/* a [ */', '// a [', 'a // [', 'a [ b [ c ] ]', ']']) assert.doesNotMatch(line, indents);
  assert.match('  ]', new RegExp(rules.decreaseIndentPattern));
});
