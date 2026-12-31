/**
 * Holds the JavaScript version against what the Java version printed (see java/Vectors.java).
 *
 *   node test/match.js vectors.jsonl
 */
import { createHash } from 'node:crypto';
import { createReadStream, readFileSync, realpathSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import * as xon from '../xon.js';
import { xonEvents, xmlEvents } from './events.js';

const latin1 = (bytes) => Buffer.from(bytes).toString('latin1');

const OPERATIONS = {
  xon: {
    'events': (d) => xonEvents(d).join('\n'),
    'copy': (d) => xon.copy(d),
    'format': (d) => xon.format(d),
    'minified': (d) => xon.format(d, { minified: true }),
    'own-lines': (d) => xon.copy(d, { attributes: 'own-lines' }),
    'toXml': (d) => xon.toXml(d),
    'toXml tidy': (d) => xon.toXml(d, { tidy: true }),
    'toXml 30': (d) => xon.toXml(d, { attributes: 30 }),
  },
  xml: {
    'events': (d) => xmlEvents(d).join('\n'),
    'toXon': (d) => xon.toXon(d),
    'toXon tidy': (d) => xon.toXon(d, { tidy: true }),
    'toXon minified': (d) => xon.toXon(d, { minified: true }),
    'toXon 30': (d) => xon.toXon(d, { attributes: 30 }),
  },
  file: {
    'toXon': (d) => xon.toXon(d),
    'toXon tidy': (d) => xon.toXon(d, { tidy: true }),
    'back': (d) => latin1(xon.toXmlFile(xon.toXon(d, { tidy: true }), { tidy: true })),
  },
};

const hash = (s) => createHash('sha256').update(s, 'utf16le').digest('hex').slice(0, 16);

/** What this version makes of a document, in the form that Java printed. */
function result(operation, input, expected) {
  try {
    const made = operation(input);
    return expected.startsWith('=') ? '=' + made : '#' + hash(made);
  } catch (e) {
    if (!(e instanceof xon.MarkupError)) throw e;
    return `!${e.line}:${e.column}: ${e.message}`;
  }
}

/** Java names half of a surrogate pair where this version names the whole character. */
const comparable = (mistake) => mistake.replace(/'(?:[\ud800-\udbff][\udc00-\udfff]?|[\udc00-\udfff])'/g, "'?'");

/** The disagreements with Java that are known, and why. */
export const KNOWN = [
  // Apache Xerces knows the names that XML 1.0 allowed until 2008. The format allows
  // today's, which have U+FEFF and characters beyond U+FFFF too.
  (d) => d.how === 'only Java refuses' && /<[\u2070\u0132]|[^]\ufeff|[^\s>;"'][\ud800-\udb7f]/.test(d.input),
  // It lets a stray colon through in a DOCTYPE's names.
  (d) => d.how === 'only JavaScript refuses'
    && /<!(?:DOCTYPE|ELEMENT|ATTLIST)\s+(?::|[^\s>[:]+:(?:[\s>[]|[^\s>[:]*:))/.test(d.input),
  // It lets anything pass for the name of an encoding, when it is given text rather than bytes.
  (d) => d.operation === 'events' && d.here.includes('is not an encoding name'),
  // It doesn't announce a declaration of the prefix xml, which changes nothing.
  (d) => d.operation === 'events' && d.input.includes('xmlns:xml='),
];

/** Lists the disagreements about one document, as { how, name, operation, java, here, input }. */
export function compare({ kind, name, input, results }) {
  const document = kind === 'file' ? new Uint8Array(readFileSync(name)) : input;
  const found = [];
  for (const [operation, java] of Object.entries(results)) {
    const here = result(OPERATIONS[kind][operation], document, java);
    const refused = [java.startsWith('!'), here.startsWith('!')];
    let how = null;
    if (refused[0] !== refused[1]) how = refused[0] ? 'only Java refuses' : 'only JavaScript refuses';
    else if (!refused[0] && java !== here) how = 'different output';
    // The two XML parsers word mistakes in their own ways, and so do the writers about places.
    else if (refused[0] && kind === 'xon' && /^!\d/.test(java)
        && comparable(java) !== comparable(here)) how = 'different mistake';
    if (how) found.push({ how, kind, name, operation, java, here, input });
  }
  return found;
}

const through = {
  'xon, xon': (d) => xon.copy(d),
  'xon, formatted': (d) => xon.format(d),
  'xon, minified': (d) => xon.copy(d, { minified: true }),
  'xon, XML, xon': (d) => xon.toXon(xon.toXml(d)),
  'xon, tidy XML, xon': (d) => xon.toXon(xon.toXml(d, { tidy: true }), { tidy: true }),
  'XML, xon, XML': (d) => xon.toXml(xon.toXon(d)),
  'XML, tidy xon, XML': (d) => xon.toXml(xon.toXon(d, { tidy: true }), { tidy: true }),
};

/** Without what is declared again. XML says that only the first counts, so its parsers report no more. */
function firstOnly(events) {
  const seen = new Set();
  return events.filter((event) => {
    const [kind, first, second] = event.split(' | ');
    if (!/^(?:attribute declaration|(?:external |unparsed )?entity)$/.test(kind)) return true;
    const what = kind.startsWith('a') ? `${first} | ${second}` : first;
    return seen.size !== seen.add(what).size;
  });
}

/**
 * Takes a document round each route five times, and lists the routes where a pass after the first
 * changes a byte, or where what the document says changes at all.
 */
export function loops({ kind, input }) {
  const events = kind === 'xml' ? xmlEvents : (text) => firstOnly(xonEvents(text));
  let before;
  try {
    before = events(input).join('\n');
    xon.toXml(kind === 'xml' ? xon.toXon(input) : input); // Its encoding may lack a name's letter.
  } catch (e) {
    if (e instanceof xon.MarkupError) return null;
    throw e;
  }
  const failures = [];
  for (const [route, step] of Object.entries(through)) {
    if (route.startsWith('XML') !== (kind === 'xml')) continue;
    const first = step(input);
    if (!route.includes('tidy') && events(first).join('\n') !== before) {
      failures.push(`${route}: the first pass changes the information`);
    }
    let current = first;
    for (let pass = 2; pass <= 5; pass++) {
      current = step(current);
      if (current !== first) {
        failures.push(`${route}: pass ${pass} changes the text`);
        break;
      }
    }
  }
  return failures;
}

async function main(files) {
  const counts = {};
  const shown = {};
  let documents = 0;
  let results = 0;
  let refused = 0;
  let looped = 0;
  for (const file of files) {
    for await (const line of createInterface({ input: createReadStream(file), crlfDelay: Infinity })) {
      const vector = JSON.parse(line);
      documents++;
      results += Object.keys(vector.results).length;
      refused += Object.values(vector.results).filter((r) => r.startsWith('!')).length;
      for (const d of compare(vector).filter((d) => !KNOWN.some((known) => known(d)))) {
        const key = `${d.kind}: ${d.how}`;
        counts[key] = (counts[key] ?? 0) + 1;
        shown[key] ??= [];
        if (shown[key].length < 400) shown[key].push(d);
      }
      const failures = vector.input === undefined ? null : loops(vector);
      if (failures) looped++;
      for (const f of failures ?? []) {
        console.log(`${vector.name}: ${f}\n  ${JSON.stringify(vector.input)}`);
        process.exitCode = 1;
      }
    }
  }
  const limit = Number(process.env.SHOW ?? 5);
  for (const [key, list] of Object.entries(shown)) {
    console.log(`\n${key}: ${counts[key]}`);
    for (const d of list.slice(0, limit)) {
      console.log(`  ${d.name}, ${d.operation}\n    Java  ${JSON.stringify(d.java).slice(0, 300)}`
        + `\n    here  ${JSON.stringify(d.here).slice(0, 300)}`);
      if (d.input && d.input.length < 1500) console.log(`    input ${JSON.stringify(d.input)}`);
    }
  }
  console.log(`\n${documents} documents, ${results} results (${refused} of them mistakes), `
    + `${Object.values(counts).reduce((a, b) => a + b, 0)} disagreements. `
    + `${looped} documents looped`);
  if (Object.keys(counts).length > 0) process.exitCode = 1;
}

if (process.argv[1] && realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url))) {
  await main(process.argv.slice(2));
}
