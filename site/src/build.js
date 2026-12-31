/**
 * Writes the site: node build.js. Every XON text on it comes from the converter.
 * With --check it writes nothing, and fails if the site isn't what it would write.
 */
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { ADDRESS, EXAMPLES, INFORMATION_ITEMS, RARITIES, RULES } from './content.js';

const here = (name) => new URL(name, import.meta.url);
const read = (name) => readFileSync(here(name), 'utf8');

const converter = '../../js/xon.js';
const { copy, format, toXml, toXon } = await import(here(converter));
const { countElements, endTags, paint } = await import('../site/paint.js');

const escapeHtml = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const same = (a, b, what) => {
  if (a !== b) throw new Error(`${what}\n--- one\n${a}\n--- other\n${b}`);
};
const bytes = (s) => Buffer.byteLength(s).toLocaleString('en');

// The examples

function convert({ file, text }) {
  const xml = text ?? read('examples/' + file);
  const xon = toXon(xml, { tidy: true });
  // The way back loses nothing: both have the same information, however it is laid out.
  same(toXon(toXml(xon), { minified: true }), toXon(xml, { tidy: true, minified: true }), 'It changes on the way back');
  same(copy(xon), xon, "It doesn't settle");
  same(format(xon), xon, "It isn't in the standard layout");
  if (countElements(xml, 'xml') !== countElements(xon, 'xon')) throw new Error(`The sides don't match up:\n${xml}`);
  return { xml, xon };
}

const sheet = (language, text, label) => `<div class="sheet ${language}">
      <p class="kind">${language.toUpperCase()} <span>${bytes(text)} bytes</span></p>
      <pre tabindex="0" role="group" aria-label="${label} in ${language.toUpperCase()}"><code>${paint(text.trimEnd(), language, { match: true })}</code></pre>
    </div>`;
const pair = ({ xml, xon }, label) => sheet('xml', xml, label) + '\n    ' + sheet('xon', xon, label);

const files = {}; // What the site has besides the page.
const documents = EXAMPLES.map((example) => ({ ...example, ...convert(example) }));
const pitch = convert({ file: 'pitch.xsl' });

function drawing({ xon, draw, result, id }) {
  if (!draw) return '';
  const html = result ? read('examples/' + result) : toXml(xon);
  return `<figure class="${id}">${html.trim()}<figcaption>${draw}</figcaption></figure>`;
}

const example = (d, i) => {
  const next = documents[(i + 1) % documents.length];
  return `    <article id="${d.id}" aria-labelledby="${d.id}-title">
    <div class="about"><div><h3 id="${d.id}-title">${d.title}</h3><p>${d.says}</p></div>${drawing(d)}</div>
    <div class="pair">
    ${pair(d, d.title)}
    </div>
    <p class="after"><a class="button open" href="#convert" data-open="${d.id}">Change it in the converter</a> <a class="next" href="#${next.id}">Next: ${next.title[0].toLowerCase()}${next.title.slice(1)}</a></p>
    </article>`;
};

// The small ones

const oneLine = (xml) => toXon(xml, { minified: true }).trim();

function row({ rule, xml, inside, before, declared, doctype = '' }) {
  const within = (text, start, end) => {
    if (!text.startsWith(start) || !text.endsWith(end)) throw new Error(`${rule}: ${text}`);
    return text.slice(start.length, text.length - end.length).trim();
  };
  let xon;
  if (xml) xon = spaced(xml);
  else if (inside) xon = within(toXon(`${doctype}<r>${inside}</r>`).replace(/^<!DOCTYPE.*?\]>\s*(?=r )/s, '').trim(), 'r [', ']');
  else if (before) xon = within(toXon(before + '<r/>').trim(), '', 'r');
  else xon = within(toXon(`<!DOCTYPE r [${declared}]><r/>`).trim(), '<!DOCTYPE r [', ']>\nr');
  const shown = xml ?? inside ?? before ?? declared;
  const painted = (text, language) => (declared ? `<span class="d">${escapeHtml(text)}</span>` : paint(text, language));
  return `<tr><td>${escapeHtml(rule)}</td><td data-l="XML"><code>${painted(shown, 'xml')}</code></td><td data-l="XON"><code>${painted(xon, 'xon')}</code></td></tr>`;
}

/** A small document on one line, spaced as people write it. It has to mean what the converter says. */
function spaced(xml) {
  const xon = toXon(xml).replace(/\s*\n\s*/g, ' ').trim();
  same(oneLine(toXml(xon)), oneLine(xml), 'putting it on one line changed it');
  return xon;
}

const plant = '<li>Bring a <em>red</em> torch</li>';
const spaceA = spaced(plant);
const spaceB = 'li\n[\n    "Bring a "\n    em   [ "red" ]\n  " torch"   ]';
same(toXml(spaceA), toXml(spaceB), 'the two layouts differ');

const ordered = '<star name="Vega" id="a1" in="Lyra"/>';

const untidy = "<star  name='Vega'\tin = 'Lyra' ></star>";
const first = toXon(untidy).trim();
const back = toXml(first).trim();
same(toXon(back).trim(), first, 'it did not settle');
same(toXml(toXon(back)).trim(), back, 'it did not settle');

const known = '<?xml-stylesheet type="text/css" href="sky.css"?>\n<!DOCTYPE sky SYSTEM "sky.dtd">';
same(toXon(`${known}<sky/>`).trim(), `${known}\nsky`, 'it is not as in XML');

const ways = ['br', 'br [ ]', 'br [ "" ]'];
for (const way of ways) same(format(way).trim(), 'br', 'the ways differ');
const comments = ['/* why */', '// why'];
for (const comment of comments) same(format(`${comment}\nbr`).trim(), `${comments[0]}\nbr`, 'the comments differ');

/** What git diff shows of a new version number in the POM, by way of xon-textconv. */
function diff() {
  const pom = documents.find((d) => d.id === 'pom');
  const newer = pom.xon.split('\n');
  const older = toXon(pom.xml.replace('5.14.4', '5.14.3'), { tidy: true }).split('\n');
  const changed = newer.findIndex((line, i) => line !== older[i]);
  if (newer.filter((line, i) => line !== older[i]).length !== 1) throw new Error('the diff should be one line');
  const cut = (line) => line.slice(4);
  return [
    ...newer.slice(changed - 2, changed).map((line) => ' ' + cut(line)),
    '-' + cut(older[changed]),
    '+' + cut(newer[changed]),
    ...newer.slice(changed + 1, changed + 3).map((line) => ' ' + cut(line)),
  ].map((line) => {
    const tag = { '-': 'del', '+': 'ins' }[line[0]] ?? 'span';
    return `<${tag}>${escapeHtml(line)}\n</${tag}>`;
  }).join('');
}

// The heap of end tags, which lands in the same places every time

const tags = [pitch, ...documents].flatMap(({ xml }) => endTags(xml));

function heap() {
  let seed = 20261229;
  const random = () => {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    return seed / 2147483648;
  };
  const spots = tags.map((tag) => {
    const x = random() * 104 - 4;
    // Highest a little right of the middle, and thin at the edges.
    const top = 0.35 + 0.65 * Math.exp(-(((x - 58) / 34) ** 2));
    return { tag, x, y: random() ** 1.25 * top * 100, turn: Math.round(random() * 76 - 38) };
  });
  spots.sort((a, b) => b.y - a.y);
  return spots.map(({ tag, x, y, turn }, i) => `<i style="--i:${spots.length - i};left:${x.toFixed(1)}%;bottom:${y.toFixed(1)}%;transform:rotate(${turn}deg)">${escapeHtml(tag)}</i>`).join('');
}

// The picture for shared links. banner.py draws it from the file that this fills in.

const shared = '<name>Vega</name>';
const sharedXon = spaced(shared);

function bannerHeap() {
  let seed = 20261229;
  const random = () => {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    return seed / 2147483648;
  };
  const some = tags.filter((tag) => tag.length < 20);
  return Array.from({ length: 34 }, (_, i) => {
    const x = Math.round((i * 397) % 1240 - 60 + random() * 40);
    const y = Math.round(500 + random() * 105);
    return `<b style="left:${x}px;top:${y}px;transform:rotate(${Math.round(random() * 40 - 20)}deg)">${escapeHtml(some[(i * 7) % some.length])}</b>`;
  }).join('');
}

const banner = read('banner.html').replace(/\{\{(\w+)\}\}/g, (_, name) => ({
  heap: bannerHeap(), xml: paint(shared, 'xml'), xon: paint(sharedXon, 'xon'),
})[name]);

// The page

const parts = {
  address: ADDRESS,
  bannerAlt: escapeHtml(`XML without the paperwork. ${shared} in XML is ${sharedXon} in XON.`).replace(/"/g, '&quot;'),
  heap: heap(),
  pitch: pair(pitch, 'The stylesheet'),
  endTagCount: String(tags.length),
  checklist: INFORMATION_ITEMS.map((name) => `<li>${name}</li>`).join(''),
  diff: diff(),
  tabs: documents.map((d) => `<a href="#${d.id}">${d.tab}</a>`).join(''),
  examples: documents.map(example).join('\n'),
  options: documents.map((d) => `<option value="${d.id}">${d.title[0].toLowerCase()}${d.title.slice(1)}</option>`).join(''),
  rules: RULES.map(row).join('\n'),
  rarities: RARITIES.map(row).join('\n'),
  spaceA: paint(spaceA, 'xon'),
  spaceB: paint(spaceB, 'xon'),
  order: `${paint(ordered, 'xml')}\n${paint(spaced(ordered), 'xon')}`,
  settle: [paint(untidy, 'xml'), paint(first, 'xon'), paint(back, 'xml'), paint(first, 'xon')].join('\n'),
  known: paint(known, 'xon'),
  oneWay: [...ways, '', ...comments].map((way) => paint(way, 'xon')).join('\n'),
};
const used = new Set();
files['index.html'] = read('page.html').replace(/\{\{(\w+)\}\}/g, (_, name) => {
  if (!(name in parts)) throw new Error(`the page asks for ${name}`);
  used.add(name);
  return parts[name];
});
for (const name of Object.keys(parts)) if (!used.has(name)) throw new Error(`nothing uses ${name}`);
files['xon.js'] = read(converter);
files['../src/banner.filled.html'] = banner;

const old = (name) => (existsSync(here('../site/' + name)) ? read('../site/' + name) : null);
const stale = Object.keys(files).filter((name) => old(name) !== files[name]);
if (!process.argv.includes('--check')) {
  for (const name of stale) writeFileSync(here('../site/' + name), files[name]);
  console.log(stale.length ? `wrote ${stale.join(', ')}` : 'nothing changed');
} else if (stale.length) {
  console.error(`Run node build.js: ${stale.join(', ')} is not what the converter gives now`);
  process.exitCode = 1;
}
