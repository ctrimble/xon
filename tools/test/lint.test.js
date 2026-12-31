import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { lint, RULES } from '../src/lint.js';
import { Lines } from '../src/parse.js';

/** What lint finds, as "line:column rule". */
const found = (text, rules) => lint(text, rules).map(({ rule, start }) => {
  const { line, column } = new Lines(text).at(start);
  return `${line + 1}:${column + 1} ${rule ?? 'error'}`;
});

const CASES = {
  'unused-prefix': {
    bad: ['a xmlns:p="u"', 'a xmlns:p="u" select="pp:b xp:c"'],
    good: ['a xmlns:p="u" [ p:b ]', 'a xmlns:p="u" [ b p:x="" ]', 'a xmlns:p="u" [ b select="@x | p:c" ]',
      'a xmlns:p="u" exclude-result-prefixes="q p"', 'a xmlns="u"', 'a xmlns:p="u" [ b type="p:int" ]',
      '<!DOCTYPE a [ <!ELEMENT p:b EMPTY> ]> a xmlns:p="u"'],
  },
  'repeated-namespace': {
    bad: ['a xmlns:p="u" [ p:b xmlns:p="u" ]', 'a xmlns="u" [ b xmlns="u" ]', 'a xmlns=""'],
    good: ['a xmlns:p="u" [ p:b xmlns:p="v" [ p:c xmlns:p="u" ] ]', 'a xmlns="u" [ b xmlns="" ]'],
  },
  'text-beside-empty': {
    bad: ['p [ br "Hello" ]', 'p [ a x="1" "Hello" ]', 'p [ br /* c */ "Hello" ]'],
    good: ['p [ br\n"Hello" ]', 'p [ <?t c?> "Hello" ]', 'p [ br [ "Hello" ] ]', 'p [ b [ c ] "Hello" ]', 'p[br "Hello"]', 'p [ /* c */ "Hello" ]', 'p [ br "\\n  " ]'],
  },
  'misleading-indent': {
    bad: ['ul [\n  li\n    em\n]', 'ul [\n  li [\n  em\n  ]\n]', 'ul [\n  li [\n    em\n]\n]', 'ul [\n\tli\n\t\t"x"\n]'],
    good: ['ul [\nli [\nem\n]\n]', 'ul [ li [ em ] ]', 'ul [\n  li\n  em\n]', 'ul [\n  li\n\tem\n]',
      'ul\n    x="1"\n    y="2" [\n  li\n]', 'ul [ li [\n  em\n] ]', 'ul [\n  li [ "a\nb" ]\n  em\n]'],
  },
  'xml-escape': {
    bad: ['a [ "x &lt; y" ]', 'a x="&#160;"', 'a [ "&#x41;" ]'],
    good: ['a [ "AT&T; x" ]', 'a [ "&copy;" ]', '<!DOCTYPE a [ <!ENTITY e "&#38;lt;"> ]> a', 'a [ /* &lt; */ ]'],
  },
  'missing-space': {
    bad: ['p [ "Hello" b [ "world" ] ]', 'p [ b [ "Hello" ] "world" ]'],
    good: ['p [ "Hello " b [ "world" ] ]', 'p [ "H" sub [ "2" ] "O" ]', 'p [ b [ "Hello" ] "." ]', 'p [ b [ "ab" ] c [ "de" ] ]'],
  },
  'says-nothing': {
    bad: ['a [ ]', 'a [ "" ]', 'a [ "" b ]'],
    good: ['a', 'a [ b ]', 'a x=""'],
  },
};

test('every rule has cases', () => assert.deepEqual(Object.keys(CASES), Object.keys(RULES)));

for (const [rule, { bad, good }] of Object.entries(CASES)) {
  test(rule, () => {
    for (const text of bad) {
      assert.deepEqual(found(text).map((f) => f.split(' ')[1]), [rule], text);
      assert.deepEqual(found(text, { [rule]: 'off' }), [], text);
      assert.equal(lint(text, { [rule]: 'error' })[0].severity, 'error');
    }
    for (const text of good) assert.ok(!found(text).some((f) => f.endsWith(rule)), text);
  });
}

test('gives every mistake, and no opinions about a broken file', () => {
  assert.deepEqual(found('a xmlns:p="u" [\n  b x=1\n  c [ "one ]\n  d y\n]\n'), ['2:5 error', '3:7 error']);
});

test('says how to write a comment from before version 0.4', () => {
  const messages = (text) => lint(text).map((f) => f.message);
  assert.deepEqual(messages('a [ # " why " ]'), ["a comment is written /* why */ in XON, not with a '#'"]);
  assert.deepEqual(messages('a [ # not "quoted\n]'),
    ["a comment is written /* not \"quoted */ in XON, not with a '#'"]);
  assert.match(messages(`a [ # "${'long '.repeat(30)}" ]`)[0], /written \/\* text \*\/ in XON/);
});

test('says how to write the XML declaration from before version 0.5', () => {
  const [{ message, start, end }, ...more] = lint('!document version="1.0"\na\n');
  assert.equal(message, 'the XML declaration is written <?xml version="1.0"?> in XON, not !document');
  assert.deepEqual([start, end, more], [0, 23, []]);
});

test('says how to write an instruction from before version 0.5', () => {
  const messages = (text) => lint(text).map((f) => f.message);
  assert.deepEqual(messages('a [ ?php "echo \\"x\\"; " ]'),
    ['an instruction is written <?php echo "x"; ?> in XON, not ?target "data"']);
  assert.deepEqual(messages('!doctype a [ &%p ] a'),
    ['a DOCTYPE is written <!DOCTYPE ...> in XON, as in XML, not !doctype']);
  assert.deepEqual(messages('<!DOCTYPE a [ &%p ]> a [ &e ]'), [
    'a reference to a parameter entity is written %p; in XON, as in XML',
    "a reference to an entity is written &e; in XON, with the ';'",
  ]);
  assert.match(messages('a [ <?p x ]')[0], /line 1 never closes/);
});

test('says what is wrong with a comment in a comment', () => {
  const [{ message, start }, ...more] = lint('a [\n  /* b /* c */ */\n]\n');
  assert.match(message, /^this '\*\/' closes nothing\. A comment ends at the first '\*\/'/);
  assert.equal(start, 19);
  assert.deepEqual(more, []);
});

test('says where a comment can go', () => {
  assert.deepEqual(found('a\n  // why\n  x="1" [\n]\n'), ['2:3 error']);
  assert.deepEqual(found('a // why\n[ b ]\n'), ['1:3 error']);
  assert.deepEqual(found('a [\n  /* never closes\n  b\n]\n'), ['2:3 error']);
  assert.deepEqual(found('a [ // -----\n]\n'), ['1:5 error']);
  assert.deepEqual(found('/* one */ a // two\n// three'), []);
});

test('the samples of the format are clean', () => {
  for (const sample of ['everything', 'pom', 'reading-list', 'reading-list.xsl']) {
    const text = readFileSync(new URL(`../../java/samples/${sample}.xon`, import.meta.url), 'utf8');
    assert.deepEqual(found(text), [], sample);
  }
});

const COMMAND = fileURLToPath(new URL('../bin/xon-lint.js', import.meta.url));
const run = (cwd, args, input) => spawnSync(process.execPath, [COMMAND, ...args], { cwd, input, encoding: 'utf8' });

test('the command line', () => {
  const folder = mkdtempSync(join(tmpdir(), 'xon-lint-'));
  mkdirSync(join(folder, 'in'));
  writeFileSync(join(folder, 'good.xon'), 'a\n');
  writeFileSync(join(folder, 'in/warn.xon'), 'a [\n  b "text"\n]\n');
  assert.equal(run(folder, ['good.xon']).status, 0);
  const warned = run(folder, ['.']);
  assert.equal(warned.status, 0);
  assert.match(warned.stdout, /^in[\\/]warn\.xon:2:5: warning: .* \[text-beside-empty\]\n$/);
  assert.equal(run(folder, ['--strict', '.']).status, 1);
  assert.equal(run(folder, ['--strict', '--off=text-beside-empty', '.']).status, 0);
  writeFileSync(join(folder, 'bad.xon'), Buffer.from('a [ "\u00e9\xff" ]\n', 'latin1'));
  const bad = run(folder, ['bad.xon']);
  assert.equal(bad.status, 1);
  assert.match(bad.stdout, /^bad\.xon:1:6: error: the bytes here are not valid UTF-8/);
  writeFileSync(join(folder, 'in/.xonlint.json'), '{ "rules": { "text-beside-empty": "error" } }');
  assert.equal(run(folder, ['in']).status, 1);
  assert.equal(run(folder, ['-'], 'a [').status, 1);
  assert.equal(run(folder, ['nothing.xon']).status, 2);
  assert.equal(run(folder, []).status, 2);
  writeFileSync(join(folder, 'in/.xonlint.json'), '{ "rules": { "nonsense": "off" } }');
  const wrong = run(folder, ['in']);
  assert.equal(wrong.status, 2);
  assert.match(wrong.stderr, /there is no rule 'nonsense'/);
});
