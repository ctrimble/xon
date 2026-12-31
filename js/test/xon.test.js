import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import {
  XonWriter, copy, decodeXml, DomBuilder, format, fromDom, guessXonStyle,
  guessXmlStyle, MarkupError, readXon, readDom, readXml, toXon, toDom, toXml, toXmlFile,
} from '../xon.js';
import { xonEvents, xmlEvents } from './events.js';
import { compare, KNOWN, loops } from './match.js';

const vectors = readFileSync(new URL('vectors.jsonl', import.meta.url), 'utf8')
  .trimEnd().split('\n').map((line) => JSON.parse(line));

test('gives what the Java version gives, byte for byte', () => {
  assert.ok(vectors.length > 500);
  const unexpected = vectors.flatMap(compare).filter((d) => !KNOWN.some((known) => known(d)));
  assert.deepEqual(unexpected, []);
});

test('parsing and writing in a loop settles at once and loses nothing', () => {
  let looped = 0;
  for (const vector of vectors) {
    const failures = loops(vector);
    if (failures) looped++;
    assert.deepEqual(failures ?? [], [], JSON.stringify(vector.input));
  }
  assert.ok(looped > 200, `${looped}`);
});

test('the XSLT sample says the same in both formats, and keeps its layout', () => {
  const sample = (name) => readFileSync(new URL('../samples/' + name, import.meta.url), 'utf8');
  for (const name of ['reading-list.xsl', 'reading-list']) {
    const xon = sample(name + '.xon');
    assert.equal(copy(xon), xon);
    const xml = toXml(xon, { tidy: true });
    assert.equal(xml, sample(name === 'reading-list' ? 'reading-list.xml' : name));
    assert.equal(toXon(xml, { tidy: true, minified: true }), copy(xon, { minified: true }));
  }
});

test('spacing between nodes comes back on the first pass', () => {
  const byHand = 'list [    odd\n\n\n   one [ "1" ]\r\n\ttwo\n  three [ "3"   ]four[   five]   ]\n\n';
  assert.equal(copy(byHand), byHand.replace('four[', 'four ['));
  assert.equal(format(byHand),
    'list [\n   odd\n\n   one [ "1" ]\n   two\n   three [ "3" ]\n   four [\n      five\n   ]\n]\n');
});

test('formatting keeps blank lines between nodes, one at a time', () => {
  const pairs = [
    ['a [\n\n b\n\n\n c "x"\n\r d\r\n\r\n]\n\n\n/*z*/\n\n',
      'a [\n b\n\n c\n "x"\n\n d\n]\n\n/*z*/\n'],
    ['a [ b\r\n  c ]', 'a [\n  b\n  c\n]\n'],
    ['p [ "a" b\n\n c d ]', 'p [ "a" b\n\n c\n d\n]\n'], // The new line stands for the rest too.
    ['p [ "a"\n\n"b" c ]', 'p [ "ab" c ]\n'], // Strings side by side are one text.
    ['p [ b\n\n""\nc ""\n\n"t" ]', 'p [\n  b\n\n  c\n\n  "t"\n]\n'],
    ['\n\n<?xml version="1.0"?>\n\n<!DOCTYPE a [\n\n <!--c-->\n\n\n <!--d-->\n\n]>\n\na',
      '<?xml version="1.0"?>\n\n<!DOCTYPE a [\n <!--c-->\n\n <!--d-->\n]>\n\na\n'],
  ];
  for (const [byHand, formatted] of pairs) {
    assert.equal(format(byHand), formatted);
    assert.equal(format(formatted), formatted);
    assert.doesNotMatch(format(byHand, { minified: true }), /\n/);
  }
});

test('formatting twice changes nothing, however little shows the indentation', () => {
  // A | is a line break and a ^ is a tab.
  for (const row of ['a [|^"t"|]', 'a [ "t" b [ c ] d|^"u"|]', 'a [ "t"|^<?p?>|"u" ]',
    '<!DOCTYPE a [|^<!ELEMENT a ANY>|^<?p q?>|]>|a', 'a [ "t" b [ "u"||^c [ "v" ]|] ]']) {
    const xon = row.replaceAll('|', '\n').replaceAll('^', '\t');
    assert.equal(guessXonStyle(xon).indent, '\t', row);
    assert.equal(guessXonStyle(xon.replaceAll('\t', '')).indent, '  ', row);
    assert.equal(format(format(xon)), format(xon));
  }
  // The usual places settle it on their own.
  assert.equal(guessXonStyle('a [\n   b\n\t"t"\n\t"u"\n]').indent, '   ');
});

test('any line break ends a line, so none is indentation', () => {
  assert.equal(format('a [\n\rb c ]'), 'a [\n  b\n  c\n]\n');
  assert.equal(format('a [\r\tb\r\tc\r]'), 'a [\n\tb\n\tc\n]\n');
  assert.equal(toXon('<a>\n\r<b/>\n</a>', { tidy: true }), 'a [\n  b\n]\n');
  assert.equal(toXon("<a>\r\t<b\r\t  x='1'\r\t  y='2'/>\r</a>", { tidy: true }),
    'a [\n\tb\n\t  x="1"\n\t  y="2"\n]\n');
});

test('blank lines survive between indented XML and XON', () => {
  const xml = '<a>\n  <b/>\n\n  <c>t</c>\n  <d>\n    <e/>\n\n    <!--f-->\n  </d>\n</a>\n';
  const xon = 'a [\n  b\n\n  c [ "t" ]\n  d [\n    e\n\n    /*f*/\n  ]\n]\n';
  assert.equal(toXon(xml, { tidy: true }), xon);
  assert.equal(toXml(xon, { tidy: true }), xml);
  assert.equal(toXon('<a>\n\n  <b/>\n \n\n  <c/>\n\n</a>', { tidy: true }), 'a [\n  b\n\n  c\n]\n');
  assert.equal(toXml('a [ b\n\n c ]'), '<a><b/><c/></a>\n');
});

test('an edit in the middle touches only its own lines', () => {
  const writer = new XonWriter();
  let dropping = false;
  const edit = Object.create(writer, {
    startElement: { value(uri, localName, qName, attributes) {
      if (qName === 'drop') dropping = true;
      if (dropping) return;
      if (qName === 'before') {
        writer.startElement('', 'new', 'new',
          [{ uri: '', localName: 'x', qName: 'x', value: '1', specified: true }]);
        writer.endElement('', 'new', 'new');
      }
      writer.startElement(uri, localName, qName, attributes);
    } },
    endElement: { value(uri, localName, qName) {
      if (!dropping) writer.endElement(uri, localName, qName);
      if (qName === 'drop') dropping = false;
    } },
    ignorableWhitespace: { value: (space) => writer.ignorableWhitespace(space) },
    characters: { value: (text) => writer.characters(text) },
    endDocument: { value: () => writer.endDocument() },
  });
  readXon('list [    odd\n\n   one [ "1" ]\n   drop\n\n   before [ "2" ]\n   c   ]\n', edit);
  assert.equal(writer.toString(),
    'list [    odd\n\n   one [ "1" ]\n\n   new x="1"\n   before [ "2" ]\n   c   ]\n');
});

test('attribute lines are a setting, with a guess', () => {
  const xml = '<a\n   b="1"\n   c="2"><d e="1"/></a>';
  assert.equal(toXon(xml), 'a\n   b="1"\n   c="2" [\n  d e="1"\n]\n');
  assert.equal(toXon(xml, { attributes: 'one-line' }), 'a b="1" c="2" [\n  d e="1"\n]\n');
  assert.equal(guessXmlStyle('<a b="1"\n   c="2"/>').hanging, true);
  assert.equal(guessXmlStyle('<a>\n\t<b>\n\t\t<c/>\n\t</b>\n</a>').indent, '\t');
  assert.equal(guessXonStyle('a [\n    b\n    c [\n        d\n    ]\n]').indent, '    ');
  assert.equal(guessXonStyle('\ufeffa [\n    b\n]').indent, '    ');
  assert.throws(() => copy('a', { attributes: 'sideways' }), TypeError);
});

test('text on the line of an empty element would look as if it belonged to it', () => {
  const pairs = [
    ['<p>a<br/>b</p>', 'p [ "a" br\n  "b"\n]\n'],
    ['<p>a<b x="1"/> <i/></p>', 'p [ "a" b x="1"\n  " "\n  i\n]\n'],
    ['<p>a<b>c</b> d</p>', 'p [ "a" b [ "c" ] " d" ]\n'],
    ['<p>\n  <b/>\n  <i/>\n</p>', 'p [ "\\n  "\n  b "\\n  "\n  i "\\n"\n]\n'],
  ];
  for (const [xml, xon] of pairs) {
    assert.equal(toXon(xml), xon);
    assert.equal(copy(xon), xon);
  }
});

test('neighbors stay apart where nothing at all would join them', () => {
  assert.equal(toXon('<a><b/><c/></a>', { minified: true }), 'a[b c]');
  assert.equal(toXon('<a><b/> <c/></a>', { minified: true }), 'a[b" "c]');
  assert.equal(toXon('<a x="1"><b y="2"/>t</a>', { minified: true }), 'a x="1"[b y="2" "t"]');
  assert.equal(copy('a[b c]'), 'a [b c]');
});

test('a carriage return on its own ends a line of the layout too', () => {
  const once = copy(' \ra\n      b="1"\n      c="2"');
  assert.equal(once, ' \ra\n      b="1"\n      c="2"');
  assert.equal(copy(once), once);
});

test('a name that starts like a byte order mark keeps it', () => {
  const xon = toXon('<\ufeffa/>', { minified: true });
  assert.equal(xon, '\n\ufeffa');
  assert.equal(toXml(xon), '<\ufeffa/>\n');
});

test('the reader says where each node is', () => {
  const places = [];
  let at;
  readXon('a [\n  b x="1"\n\n  c [ "t" ] d\n  ]', {
    setDocumentLocator: (locator) => { at = locator; },
    startElement: (uri, name) => places.push(`${name} ${at.line}:${at.column}`),
    endElement: (uri, name) => places.push(`/${name} ${at.line}:${at.column}`),
  });
  assert.deepEqual(places, ['a 1:4', 'b 2:10', '/b 2:10', 'c 4:6', '/c 4:12', 'd 4:14', '/d 4:14',
    '/a 5:4']);
});

test('comments are written as in C', () => {
  const same = [
    ['a[//c\n//\t\n//  d e\r"x"//f\r\n]//', 'a[/* c *//**//* d e */"x"/* f */]/**/'],
    ['a[/*1\r\n2\r3*/]', 'a[/*1\n2\n3*/]'],
    ['a[//*\\/ */ x\n]', 'a[/* *\\\\/ *\\/ x */]'], // Nothing after // is an escape.
    ['a [ /*c*/ b /*d*/ "t" ]', 'a[/*c*/b/*d*/"t"]'],
  ];
  for (const [xon, minified] of same) {
    assert.equal(copy(xon, { minified: true }), minified);
    assert.equal(copy(minified, { minified: true }), minified);
  }
  const texts = ['', ' why ', '*/', '*\\/', '*\\\\/', '\\n \\', '/*', '//', '"', '*', ' one\n two '];
  for (const text of texts) {
    const xon = toXon(`<a><!--${text}--></a>`, { minified: true });
    assert.equal(toXml(xon), `<a><!--${text}--></a>\n`);
    assert.equal(xmlEvents(`<a><!--${text}--></a>`)[1], `comment | ${text}`);
  }
  assert.equal(toXon('<a><!--*/ *\\/--></a>', { minified: true }), 'a[/**\\/ *\\\\/*/]');
});

test('a comment has no place inside the start of an element', () => {
  for (const wrong of ['a/*c*/[b]', 'a//c\n//d\n[b]', 'a /*c*/ x="1"', 'a x=/*c*/"1"', '<?xml/*c*/version="1.0"?>a']) {
    assert.throws(() => copy(wrong), /Move it in front/, wrong);
  }
  assert.throws(() => copy('a[# "c"]'), /written \/\* text \*\//);
  assert.throws(() => copy('a[/* *\\/ ]'), /line 1 never closes/);
  assert.throws(() => copy('a // ---'), /can't contain "--"/);
});

test("instructions have XML's own ends, and hold anything else as it is", () => {
  assert.deepEqual(xonEvents('a[<?p  x "y" \\n [ \r\n/*c*/ ?>"t"<?q ?>]').slice(1, 4),
    ['instruction | p | x "y" \\n [ \n/*c*/ ', 'text t', 'instruction | q | ']);
  assert.equal(format('p [ "Hello " <?php echo $name; ?> "!" ]'), 'p [ "Hello " <?php echo $name; ?> "!" ]\n');
  for (const [old, message] of [
    ['a[?p "x"]', /written <\?target data\?> in XON/],
    ['?xml version="1.0" a', /written <\?xml version="1.0"\?> in XON, not \?xml/],
    ['!document version="1.0" a', /written <\?xml version="1.0"\?> in XON, not !document/],
    ['a[<?p x]', /line 1 never closes/],
  ]) assert.throws(() => copy(old), message);
});

const SAMPLE = `<?xml version="1.0"?>
<!DOCTYPE book [
  <!ENTITY chapter2 SYSTEM "chapter2.xml">
]>
<?xml-stylesheet type="text/xsl" href="book.xsl"?>
/* The part XON changes starts here. */
book id="b1" [
  title [ "Dune" ]
  &chapter2;
]
`;

test('a DOCTYPE is the same in both formats', () => {
  assert.equal(copy(SAMPLE), SAMPLE);
  assert.equal(format(SAMPLE), SAMPLE);
  assert.equal(toXml(SAMPLE), SAMPLE.replace('  <!ENTITY', '<!ENTITY').replace(/\/\*(.*)\*\/[^]*/, `<!--$1-->
<book id="b1"><title>Dune</title>&chapter2;</book>
`));
  // As in an XML file: comments, references to other declarations, and both kinds of quotes.
  const doctype = `<!DOCTYPE p:a PUBLIC "-//X//Y'Z" 'a.dtd' [
  <!-- what an <em> holds -->
  <!ELEMENT p:a (#PCDATA|em)*>
  <!ENTITY % common '<!ATTLIST em x CDATA "1">'>
  %common;
  <!ATTLIST em y (b|c) #REQUIRED>
  <!ENTITY said '"Hi," &who; said.'>
  <?p c?>
]>`;
  const there = toXon(`${doctype}<p:a xmlns:p="u"/>`, { minified: true });
  assert.deepEqual(xonEvents(there), xonEvents(`${doctype} p:a xmlns:p="u"`));
  assert.deepEqual(xmlEvents(toXml(there)), xmlEvents(`${doctype}<p:a xmlns:p="u"/>`));
  assert.match(there, /<!ENTITY said '"Hi," &who; said\.'>/);
});

test('attributes of an element that follow each other are one declaration', () => {
  const each = '<!ATTLIST a b CDATA "1"><!ATTLIST a c ID #IMPLIED><!ATTLIST d e CDATA #FIXED "2">';
  const xon = `<!DOCTYPE a [
  <!ATTLIST a
    b CDATA "1"
    c ID #IMPLIED>
  <!ATTLIST d e CDATA #FIXED "2">
]>
a b="1"
`;
  assert.equal(toXon(`<!DOCTYPE a [${each}]><a b="1"/>`), xon);
  assert.equal(format(`<!DOCTYPE a [${each}]>a b="1"`), xon);
  // Copying keeps them apart if they are, and so does anything in between.
  const apart = '<!DOCTYPE a [\n  <!ATTLIST a b CDATA "1">\n  <!ATTLIST a c ID #IMPLIED>\n]>\na\n';
  assert.equal(copy(apart), apart);
  assert.match(format(apart.replace('\n  <!ATTLIST a c', '\n\n  <!ATTLIST a c')), /"1">\n\n  <!ATTLIST a c/);
  assert.match(format(apart.replace('  <!ATTLIST a c', '  <!--c-->\n  <!ATTLIST a c')), /"1">\n  <!--c-->\n  <!ATTLIST a c/);
});

test('a parameter entity stays a reference, and what it says counts', () => {
  const xon = '<!DOCTYPE a [\n  <!ENTITY % p \'<!ATTLIST a b CDATA "1">\'>\n  %p;\n]>\na\n';
  assert.equal(copy(xon), xon);
  assert.equal(toXon(toXml(xon)), xon);
  assert.ok(xonEvents(xon).includes('attribute |  | b | CDATA | default | 1'));
});

test('an entity keeps its semicolon between nodes, and means nothing in a string', () => {
  const doctype = '<!DOCTYPE a SYSTEM "s">';
  assert.equal(toXon(`${doctype}<a>x&e;y&lt;</a>`, { minified: true }), `${doctype}a["x"&e;"y<"]`);
  assert.equal(toXml(`${doctype}a["x"&e;"&e;"]`), `${doctype}\n<a>x&e;&amp;e;</a>\n`);
});

test('what earlier versions wrote is a mistake that shows the new form', () => {
  for (const [old, message] of [
    ['!doctype a a', /written <!DOCTYPE \.\.\.> in XON, as in XML, not !doctype/],
    ['<!DOCTYPE a [ !element a "ANY" ]> a', /written <!ELEMENT \.\.\.> in XON/],
    ['<!DOCTYPE a [ !attribute a b ]> a', /written <!ATTLIST \.\.\.> in XON/],
    ['<!DOCTYPE a [ !entity e "x" ]> a', /written <!ENTITY \.\.\.> in XON/],
    ['<!DOCTYPE a [ !notation n system="x" ]> a', /written <!NOTATION \.\.\.> in XON/],
    ['<!DOCTYPE a [ &%p ]> a', /like %name;/],
    ['<!DOCTYPE a [ /* c */ ]> a', /written <!-- text -->/],
    ['<!DOCTYPE a [ // c\n ]> a', /written <!-- text -->/],
    ['a [ <!-- c --> ]', /written \/\* text \*\/ in XON/],
    ['a [ &e ]', /written &e; in XON/],
    ['a [ &lt; ]', /stands for a character, which goes in a string in XON: "<"/],
    ['a [ &#169; ]', /goes in a string in XON: "\u00a9"/],
  ]) assert.throws(() => copy(old), message, old);
});

test('mistakes say where they are', () => {
  const where = (work) => {
    try {
      work();
    } catch (e) {
      assert.ok(e instanceof MarkupError);
      return `${e.line}:${e.column}: ${e.message}`;
    }
    return assert.fail('no mistake found');
  };
  assert.equal(where(() => readXon('a [\n  b\n  , ]', {})),
    '3:3: children are separated by whitespace, not commas');
  assert.equal(where(() => readXml('<a>\n  <b>\n</a>', {})),
    '3:4: </a> closes <b>, which opened on line 2');
  assert.equal(where(() => readXml('<a>\n  &nbsp;</a>', {})),
    "2:9: the entity 'nbsp' is not declared");
  assert.equal(where(() => readXml('<!DOCTYPE a [<!ENTITY e "<b>">]>\n<a>\n &e;</a>', {})),
    "3:5: the entity 'e' ends inside an element that it opens");
  // What only the writer can tell still has a place.
  assert.equal(where(() => toXml('<?xml version="1.0" encoding="US-ASCII"?>\n\u00e9')),
    "2:2: the encoding US-ASCII can't hold all of <\u00e9");
});

test('whitespace that would join two names is a mistake', () => {
  for (const wrong of ['<!ELEMENT a (b c)>', '<!ATTLIST a b (x y) #IMPLIED>']) {
    assert.throws(() => xonEvents(`<!DOCTYPE a [ ${wrong} ]> a`), /content model|attribute type/);
  }
  assert.equal(copy('<!DOCTYPE a [ <!ELEMENT a ( b , c )> ]> a', { minified: true }),
    '<!DOCTYPE a[<!ELEMENT a (b,c)>]>a');
});

test('a line break survives in an attribute that a DTD gives a type', () => {
  const xml = '<!DOCTYPE a [\n<!ATTLIST a b NMTOKENS #IMPLIED>\n]>\n<a b="&#10;1"/>\n';
  assert.equal(toXml(toXon(xml)), xml);
});

test('characters outside the first plane survive in an entity', () => {
  assert.match(toXon('<!DOCTYPE a [<!ENTITY e "\u{1f600}">]><a>&e;</a>'), /\na \[ "\u{1f600}" \]/u);
});

test('an entity that vanishes from an attribute is reported', () => {
  const xml = '<!DOCTYPE a SYSTEM "a.dtd">\n<a b="x&nbsp;y">&nbsp;</a>';
  assert.deepEqual(readXml(xml, {}).lostReferences, [{ name: 'nbsp', line: 2 }]);
  assert.match(toXon(xml), /b="xy" \[ &nbsp; \]/);
});

test('a default can only use an entity declared before it', () => {
  const read = (subset, id = '') => readXml(`<!DOCTYPE a ${id} [${subset}]><a/>`, {});
  const use = '<!ATTLIST a b CDATA "&x;">';
  for (const id of ['', 'SYSTEM "a.dtd"']) {
    assert.throws(() => read(use, id), /declared/);
    assert.throws(() => read(`${use}<!ENTITY x "1">`, id), /declared/);
    assert.throws(() => read(`<!ENTITY y "&x;"><!ATTLIST a b CDATA "&y;">`, id), /declared/);
    read(`<!ENTITY x "1">${use}`, id);
  }
  // An unread parameter entity may have declared it, so the loss is reported instead.
  assert.deepEqual(read(`%p;${use}`).lostReferences, [{ name: 'x', line: 1 }]);
});

test('entities that grow without end are refused', () => {
  let dtd = '<!ENTITY e0 "0123456789">';
  for (let i = 1; i < 12; i++) dtd += `<!ENTITY e${i} "${`&e${i - 1};`.repeat(10)}">`;
  assert.throws(() => readXml(`<!DOCTYPE a [${dtd}]><a>&e11;</a>`, {}), /expand to more text/);
  assert.throws(() => readXml(`<!DOCTYPE a [${dtd}]><a b="&e11;"/>`, {}), /expand to more text/);
});

test('deep nesting is no problem', () => {
  const depth = 100_000;
  const deep = 'a['.repeat(depth) + '"x"' + ']'.repeat(depth);
  assert.equal(copy(deep, { minified: true }), deep);
  assert.equal(toXon(toXml(deep), { minified: true }), deep);
});

test('files in other encodings come back as the same bytes', () => {
  const files = [
    ['utf8', '<a>\u00e9\u4e2d\u{1f600}</a>\n'],
    ['utf16le', '\ufeff<a>\u00e9\u4e2d</a>\n', 'UTF-16'],
    ['utf16le', '<?xml version="1.0" encoding="UTF-16LE"?>\n<a>\u4e2d</a>\n'],
    ['latin1', '<?xml version="1.0" encoding="iso-8859-1" standalone="no"?>\n'
      + '<a b="\u00e9&#20013;">\u0085\u00e9&#20013;&#128512;<!--\u00e9--></a>\n'],
    ['latin1', '<?xml version="1.0" encoding="windows-1252"?>\n<a>\u0080&#20013;</a>\n'],
    ['latin1', '<?xml version="1.0" encoding="US-ASCII"?>\n<a>&#233;</a>\n'],
    ['latin1', '<?xml version="1.0" encoding="Shift_JIS"?>\n<a>&#20013;</a>\n'],
  ];
  for (const [charset, xml] of files) {
    let bytes = new Uint8Array(Buffer.from(xml, charset));
    const xon = toXon(bytes);
    if (xml.startsWith('\ufeff')) { // With no version to go by, UTF-16 is written high byte first.
      assert.match(xon, /^<\?xml encoding="UTF-16"\?>\n/);
      bytes = new Uint8Array(Buffer.from(bytes).swap16());
    }
    assert.deepEqual(toXmlFile(xon), bytes, xml);
  }
  assert.match(toXon(new Uint8Array(Buffer.from(files[4][1], 'latin1'))), /\u20ac/);
  assert.throws(() => decodeXml(Uint8Array.of(0x3c, 0x61, 0xe9, 0x3e)), MarkupError);
});

test('a pipeline can leave prefixes to the writer', () => {
  const writer = new XonWriter({ minified: true });
  writer.startDocument();
  writer.startElement('urn:a', 'r', 'p:r', [
    { uri: 'urn:b', localName: 'x', qName: '', value: '1' },
    { uri: '', localName: 'y', qName: 'y', value: '2' },
  ]);
  writer.startElement('urn:a', 'c', '');
  writer.endElement();
  writer.endElement();
  writer.endDocument();
  assert.equal(writer.toString(),
    'p:r ns1:x="1" y="2" xmlns:p="urn:a" xmlns:ns1="urn:b"[p:c]');
});

test('the writers refuse what XML can\'t hold', () => {
  for (const text of ['a\u0001', '\ud83d']) {
    const writer = new XonWriter();
    writer.startElement('', 'a', 'a');
    writer.characters(text);
    assert.throws(() => writer.endElement(), MarkupError);
  }
});

test('the command line', () => {
  const run = (input, ...args) => {
    const cli = fileURLToPath(new URL('../cli.js', import.meta.url));
    const { status, stdout, stderr } = spawnSync(process.execPath, [cli, ...args], { input });
    return [status, stdout.toString(), stderr.toString()];
  };
  assert.deepEqual(run('<a>\n  <b/>\n</a>', 'to-xon', '--tidy'), [0, 'a [\n  b\n]\n', '']);
  assert.deepEqual(run('a [ b ]', 'to-xml', '--tidy'), [0, '<a>\n  <b/>\n</a>\n', '']);
  assert.deepEqual(run('a [ ', 'copy'), [1, '',
    "input:1:5: the document ends inside 'a', which opened on line 1\n"]);
  // XON is UTF-8, and the encoding that it names is for its form as XML.
  const latin = '<?xml version="1.0" encoding="ISO-8859-1"?>\na [ "\u00e9\u4e2d" ]\n';
  assert.deepEqual(run(latin, 'copy'), [0, latin, '']);
  assert.deepEqual(run(Buffer.from('a [ "\u00e9" ]', 'latin1'), 'copy'), [1, '',
    "input:1:1: the bytes here are not valid in the document's encoding\n"]);
  assert.equal(run('', 'sideways')[0], 2);
  for (const command of ['help', 'version']) {
    assert.match(run('', command)[1],
      /^XON: XML Object Notation\nMore information per byte, but not terse\.\n/);
  }
});

// The rest needs a DOM, and Node has none. jsdom is one, if it is installed.

const jsdom = await import('jsdom').catch(() => null);
const skip = jsdom ? false : 'jsdom is not installed';
const window = jsdom && new jsdom.JSDOM().window;
const implementation = window?.document.implementation;

test('a DOM gets everything it has room for, and says what it has not', { skip }, () => {
  const sample = vectors.find((v) => v.input.includes("xmlns:unused='urn:3'")).input;
  const { document, lost } = toDom(toXon(sample), implementation);
  assert.equal(document.documentElement.getAttributeNS('urn:1', 'x'), '1');
  assert.equal(document.documentElement.getAttributeNode('xmlns:p').namespaceURI,
    'http://www.w3.org/2000/xmlns/');
  assert.deepEqual(lost, [{ what: 'layout', names: ['spacing between nodes'] }]);
  assert.equal(fromDom(document), toXon(sample));

  const everything = '<?xml version="1.0"?>\n<!DOCTYPE a SYSTEM "a.dtd" ['
    + ' <!ATTLIST a b CDATA "1"> <!--c--> ]>\na [ &gone; "x" ]\n';
  assert.deepEqual(toDom(everything, implementation).lost, [
    { what: 'declaration', names: ['version'] },
    { what: 'layout', names: ['spacing between nodes'] },
    { what: 'declarations', names: ['attribute a b', 'a comment'] },
    { what: 'defaults', names: ['a b'] },
    { what: 'entities', names: ['gone'] },
  ]);
  assert.equal(fromDom(toDom(everything, implementation).document),
    '<!DOCTYPE a SYSTEM "a.dtd">\na b="1" [ "x" ]\n');
});

/** What a DOM can hold of a document's events. */
const forDom = (events) => {
  const kept = [];
  let inDoctype = false;
  for (const event of events) {
    if (event === 'end doctype') inDoctype = false;
    if (inDoctype || /^(document|entity reference) /.test(event)) continue;
    if (event.startsWith('doctype')) inDoctype = true;
    const last = kept.length - 1;
    // Text on both sides of a lost reference is one text.
    if (event.startsWith('text ') && kept[last]?.startsWith('text ')) kept[last] += event.slice(5);
    else if (event.startsWith('doctype')) kept.push(event.replace(/ \| $/, ' | null'));
    else kept.push(event.replace(/ \| [A-Z]+ \| (specified|default) \| /, ' | CDATA | specified | '));
  }
  return kept;
};

test('through a DOM and back, only that much is lost, and only once', { skip }, () => {
  let checked = 0;
  for (const { kind, input } of vectors) {
    let xon;
    try {
      xon = kind === 'xml' ? toXon(input) : copy(input);
    } catch {
      continue;
    }
    if (xon.includes('version="1.1"')) continue; // It has no place for what only 1.1 allows.
    const { document } = toDom(xon, implementation);
    const once = fromDom(document);
    assert.deepEqual(forDom(xonEvents(once)), forDom(xonEvents(xon)), xon);
    assert.equal(fromDom(toDom(once, implementation).document), once);
    checked++;
  }
  assert.ok(checked > 200, `${checked}`);
});

test("the platform's own parser and this one build the same DOM", { skip }, () => {
  let checked = 0;
  for (const { kind, input } of vectors) {
    if (kind !== 'xml' || /<!ENTITY|<!ATTLIST|version=.1\.1/.test(input)) continue;
    if (/PUBLIC '[^']*\n/.test(input)) continue; // jsdom keeps line breaks in a public identifier.
    let own;
    try {
      own = xmlEvents(input);
    } catch {
      continue;
    }
    if (own.some((e) => e.startsWith('entity reference'))) continue;
    const parsed = new window.DOMParser().parseFromString(input, 'application/xml');
    if (parsed.querySelector('parsererror')) continue; // jsdom's parser is stricter in places.
    const writer = new XonWriter();
    readDom(parsed, writer);
    const comparable = (events) => forDom(events).filter((e) => !e.startsWith('doctype'));
    assert.deepEqual(comparable(xonEvents(writer.toString())), comparable(own), input);
    checked++;
  }
  assert.ok(checked > 40, `${checked}`);
});

test('nodes that a script made get the declarations they need', { skip }, () => {
  const document = implementation.createDocument('urn:a', 'r', null);
  const child = document.documentElement.appendChild(document.createElementNS('urn:b', 'p:c'));
  child.setAttributeNS('urn:c', 'q:d', '1');
  child.appendChild(document.createElementNS(null, 'e'));
  assert.equal(fromDom(document, { minified: true }),
    'r xmlns="urn:a"[p:c q:d="1" xmlns:p="urn:b" xmlns:q="urn:c"[e xmlns=""]]');
  assert.throws(() => new DomBuilder(null), /DOMImplementation/);
});
