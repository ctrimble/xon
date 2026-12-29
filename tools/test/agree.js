/**
 * Holds the reader that carries on against what the strict Java reader printed (java/Vectors.java).
 *
 *   node test/agree.js vectors.jsonl...
 */
import { createHash } from 'node:crypto';
import { createReadStream, realpathSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { firstStrictly, Lines, parse } from '../src/parse.js';
import { eventsOf } from './events.js';

const hash = (s) => createHash('sha256').update(s, 'utf16le').digest('hex').slice(0, 16);

/** Java shows half of a surrogate pair, or a line break, where this names the whole. */
const comparable = (s) => s.replace(/'\r?\n?'(?=$)/, 'the end of the line')
  .replace(/'(?:[\ud800-\udbff][\udc00-\udfff]?|[\udc00-\udfff])'/g, "'?'");

export function disagreement({ input, results }) {
  const java = results.events;
  const tree = parse(input);
  if (!java.startsWith('!')) {
    if (tree.errors.length > 0) return `only refused here: ${tree.errors[0].message}`;
    const events = eventsOf(tree).join('\n');
    return java === (java[0] === '=' ? `=${events}` : `#${hash(events)}`) ? null : 'other events';
  }
  if (tree.errors.length === 0) return `not refused here: ${java}`;
  const first = firstStrictly(input);
  const bom = input.startsWith('\ufeff');
  const { line, column } = new Lines(input).at(first.strictly);
  const here = `!${line + 1}:${column + 1 - (bom && line === 0 ? 1 : 0)}: ${first.message}`;
  return comparable(here) === comparable(java) ? null : `Java ${java}\n  here ${here}`;
}

async function main(files) {
  let documents = 0;
  let mistakes = 0;
  let found = 0;
  for (const file of files) {
    for await (const line of createInterface({ input: createReadStream(file), crlfDelay: Infinity })) {
      const vector = JSON.parse(line);
      documents++;
      if (vector.results.events.startsWith('!')) mistakes++;
      const d = disagreement(vector);
      if (d && found++ < Number(process.env.SHOW ?? 5)) {
        console.log(`${vector.name}: ${d}\n  ${JSON.stringify(vector.input)}\n`);
      }
    }
  }
  console.log(`${documents} documents (${mistakes} with mistakes), ${found} disagreements`);
  process.exitCode = found > 0 ? 1 : 0;
}

if (process.argv[1] && realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url))) {
  await main(process.argv.slice(2));
}
