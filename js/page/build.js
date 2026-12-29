/** Puts the module and the samples into the page: node page/build.js writes page/index.html. */
import { readFileSync, writeFileSync } from 'node:fs';
import samples from './samples.js';

const read = (name) => readFileSync(new URL(name, import.meta.url), 'utf8');
const module = read('../xon.js');
const data = JSON.stringify(samples, null, 2).replace(/</g, '\\u003c');
if (/<\/?script/i.test(module)) throw new Error('the module would end the script it is in');
const page = read('page.html')
  .replace('/*MODULE*/', () => module)
  .replace('/*SAMPLES*/[]', () => data);
writeFileSync(new URL('index.html', import.meta.url), page);
