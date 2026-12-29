import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { format, readXon } from '../../js/xon.js';
import { parse, walk } from '../src/parse.js';
import { disagreement } from './agree.js';
import { eventsOf } from './events.js';
import { written } from './repaired.js';

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
const vectors = read('vectors.jsonl').trim().split('\n').map((line) => JSON.parse(line));
const SAMPLES = ['everything', 'pom', 'reading-list', 'reading-list.xsl']
  .map((name) => read(`../../java/samples/${name}.xon`));

const says = (text) => eventsOf(parse(text)).join('\n');
const mistakes = (text) => {
  const { errors, lines } = parse(text);
  return errors.map((e) => `${lines.at(e.start).line + 1}: ${e.message}`);
};

test('agrees with the strict Java reader', () => {
  for (const vector of vectors) assert.equal(disagreement(vector), null, JSON.stringify(vector.input));
});

test('agrees with the strict JavaScript reader on files cut off anywhere', () => {
  for (const text of SAMPLES) {
    for (let end = 0; end <= text.length; end += 1 + (text.length >> 9)) {
      const cut = text.slice(0, end);
      let refused = false;
      try {
        readXon(cut, {});
      } catch {
        refused = true;
      }
      assert.equal(parse(cut).errors.length > 0, refused, JSON.stringify(cut.slice(-60)));
    }
  }
});

test('what it repairs needs no more repairs', () => {
  const texts = [...vectors.map((v) => v.input),
    ...SAMPLES.flatMap((s) => Array.from({ length: 60 }, (_, i) => s.slice(0, Math.floor((s.length * i) / 60))))];
  for (const text of texts) {
    const tree = parse(text);
    if (tree.errors.length === 0 || !tree.root) continue;
    const again = parse(written(tree));
    assert.deepEqual(again.errors, [], JSON.stringify(text));
    if (!tree.children.some((n) => n.early)) {
      assert.deepEqual(eventsOf(again), eventsOf(tree), JSON.stringify(text));
    }
  }
});

test('its places are in order, and inside each other', () => {
  for (const { input } of vectors) {
    for (const node of walk(parse(input))) {
      assert.ok(node.start <= node.end && node.end <= input.length);
      let last = node.start;
      for (const child of node.children ?? []) {
        if (child.moved || child.early) continue; // These were somewhere else.
        assert.ok(child.start >= last && child.end <= node.end, JSON.stringify(input));
        last = child.start;
      }
    }
  }
});

const BOOKS = `list [
  book id="dune" pages="412" [
    title [ "Dune" ]
    author [ "Frank Herbert" ]
  ]
  book id="emma" [
    title [ "Emma" ]
  ]
]
`;

const SLIPS = {
  'a closing quote in text': ['"Dune" ]', '"Dune ]', '3: the text that opened on line 3 never closes'],
  'a closing quote in a value': ['id="dune"', 'id="dune', '2: the text that opened on line 2 never closes'],
  'both quotes of a value': ['"412"', '412', "2: expected text in double quotes but found '4'"],
  'a closing bracket on a line': ['"Dune" ]', '"Dune"', "3: 'title' has no ']'"],
  'a closing bracket of a block': ['Herbert" ]\n  ]', 'Herbert" ]', "2: 'book' has no ']'"],
  'an opening bracket on a line': ['title [ "Dune"', 'title "Dune"', "3: 'title' has a ']' but no '['"],
  'an opening bracket of a block': ['pages="412" [', 'pages="412"', "2: 'book' has a ']' but no '['"],
};

for (const [what, [from, to, message]] of Object.entries(SLIPS)) {
  test(`finds and repairs a missing piece: ${what}`, () => {
    const broken = BOOKS.replace(from, to);
    assert.notEqual(broken, BOOKS);
    assert.deepEqual(mistakes(broken), [message]);
    assert.equal(says(broken), says(BOOKS));
  });
}

test('a bracket too many is blamed where it is', () => {
  const broken = BOOKS.replace('"Emma" ]\n', '"Emma" ]\n    ]\n');
  assert.deepEqual(mistakes(broken), ["8: this ']' closes nothing"]);
  assert.equal(says(broken), says(BOOKS));
});

test('indentation never changes what a valid file means', () => {
  const odd = 'a [\n  b\n    c [\n"x"\n      ] d ]\n';
  assert.deepEqual(mistakes(odd), []);
  assert.equal(says(odd), says('a[b c["x"]d]'));
});

test('takes a deep file and a long one', () => {
  const deep = 'a [ '.repeat(50000);
  assert.equal(parse(deep).errors.length, 1);
  const long = 'a [\n' + '  b x="1" [ "text\nof two lines" ]\n'.repeat(20000);
  const start = performance.now();
  assert.equal(parse(long).errors.length, 1);
  assert.ok(performance.now() - start < 5000);
});

test('formatting gives the bytes of the Java version, and is then done', () => {
  const hash = (s) => createHash('sha256').update(s, 'utf16le').digest('hex').slice(0, 16);
  for (const { input, results } of vectors) {
    if (parse(input).errors.length > 0) continue;
    const once = format(input);
    assert.equal(`#${hash(once)}`, results.format);
    assert.equal(format(once), once);
  }
});

/** Every line is a broken document, what the Java version makes of it, and the places it reports. */
test('repairs as the Java version does', () => {
  for (const line of read('../../java/samples/broken.jsonl').trim().split('\n')) {
    const { broken, repaired, places } = JSON.parse(line);
    const tree = parse(broken);
    if (tree.root) assert.equal(says(broken), says(repaired), JSON.stringify(broken));
    else assert.match(repaired, /^document\b/m);
    const found = tree.repairs.map(({ place }) => {
      const { line: row, column } = tree.lines.at(place);
      return `${row + 1}:${column + 1}`;
    });
    assert.deepEqual(found.sort(), places.sort(), JSON.stringify(broken));
  }
});
