#!/usr/bin/env node
/** The command line, with the commands and options of the Java version. */
import { readFileSync, writeFileSync } from 'node:fs';
import {
  copy, decodeXml, format, MarkupError, toXmlFile, toXon,
} from './xon.js';

const TITLE = `XON: XML Object Notation
More information per byte, but not terse.
`;

const USAGE = `${TITLE}
usage:
  to-xon   [--tidy] [--min] [--attributes=WHERE] [in.xml [out.xon]]
  to-xml   [--tidy] [--attributes=WHERE] [in.xon [out.xml]]
  copy     [in.xon [out.xon]]
  format   [--min] [--attributes=WHERE] [in.xon [out.xon]]
  help
  version

With no file, or -, it reads standard input and writes standard output.

to-xon --tidy     drop the line breaks and spaces that only indent the XML, but
                  keep its blank lines
to-xml --tidy     indent the XML
copy              parse and write again, keeping the spacing between nodes
format            parse and write again, in the standard layout, keeping blank lines
                  between nodes

--min             no spaces or line breaks that the format doesn't need
--attributes=     WHERE a tag with two or more attributes puts them:
    guess         as the input mostly does (the default)
    one-line      beside the name
    own-lines     on a line each
    N             on a line each, if the tag is longer than N characters
`;

const args = process.argv.slice(2);
const flag = (name) => args.includes(name) && args.splice(args.indexOf(name), 1).length > 0;
const options = { tidy: flag('--tidy'), minified: flag('--min') };
const attributes = args.find((a) => a.startsWith('--attributes='));
if (attributes) {
  args.splice(args.indexOf(attributes), 1);
  options.attributes = attributes.slice(13);
}
const [command, from = '-', to = '-'] = args;

if (/^(--)?help$/.test(command)) {
  process.stdout.write(USAGE);
} else if (/^(--)?version$/.test(command)) {
  const { version } = JSON.parse(readFileSync(new URL('package.json', import.meta.url), 'utf8'));
  process.stdout.write(`${TITLE}\nversion ${version}\n`);
} else {
  const convert = { 'to-xon': toXon, 'to-xml': toXmlFile, copy, format }[command];
  const known = !options.attributes || /^(guess|one-line|own-lines|\d+)$/.test(options.attributes);
  if (convert && known && !args.some((a) => a.startsWith('--'))) {
    run(convert);
  } else {
    process.stderr.write(USAGE);
    process.exitCode = 2;
  }
}

function run(convert) {
  try {
    const bytes = readFileSync(from === '-' ? 0 : from);
    // XON is always UTF-8.
    const input = command === 'to-xon' ? bytes : decodeXml(bytes).text;
    const output = convert(input, options);
    if (to === '-') process.stdout.write(output);
    else writeFileSync(to, output);
  } catch (e) {
    if (!(e instanceof MarkupError)) throw e;
    const place = e.line ? `:${e.line}:${e.column}` : '';
    process.stderr.write(`${from === '-' ? 'input' : from}${place}: ${e.message}\n`);
    process.exitCode = 1;
  }
}
