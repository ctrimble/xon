#!/usr/bin/env node
/** Prints an XML file as XON for git diff. The README has the two lines that set it up. */
import { readFileSync } from 'node:fs';
import { shown } from '../src/textconv.js';

const args = process.argv.slice(2);
const files = args.filter((a) => a !== '--exact');
if (files.length !== 1 || files[0].startsWith('--')) {
  process.stderr.write('usage: xon-textconv [--exact] FILE.xml\n\n'
    + 'Prints the XML file as XON, for looking at in git diff.\n\n'
    + '--exact   show the whitespace that indents the XML too\n');
  process.exit(2);
}
process.stdout.write(shown(readFileSync(files[0]), { exact: args.includes('--exact') }));
