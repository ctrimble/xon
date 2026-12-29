/**
 * Bundles each program into one file in dist/, and the extension into dist/xon-VERSION.vsix, along with
 * the license of every package that ends up in it.
 */
import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { build } from 'esbuild';

const { version } = JSON.parse(readFileSync('package.json', 'utf8'));
const common = { bundle: true, platform: 'node', target: 'node18', format: 'cjs', logLevel: 'warning' };

for (const program of ['xon-lint', 'xon-language-server', 'xon-textconv']) {
  const { metafile } = await build({
    ...common, entryPoints: [`bin/${program}.js`], outfile: `dist/${program}.cjs`, metafile: true,
  });
  if (packagesIn(metafile).length > 0) throw new Error(`${program} should need no packages`);
}
const { metafile } = await build({
  ...common, metafile: true, entryPoints: ['editor/extension.js'], outfile: 'editor/dist/extension.js',
  external: ['vscode'], minify: true, legalComments: 'eof',
});
mkdirSync('editor/dist', { recursive: true });
copyFileSync('dist/xon-language-server.cjs', 'editor/dist/server.js');
writeFileSync('editor/THIRD-PARTY-NOTICES.txt', notices(packagesIn(metafile)));

// vsce runs no scripts here, and without dependencies to collect it packs just these files.
const vsce = createRequire(import.meta.url).resolve('@vscode/vsce/package.json').replace(/package\.json$/, 'vsce');
execFileSync(process.execPath, [vsce, 'package', '--no-dependencies', '--allow-missing-repository',
  '--skip-license', '--out', `../dist/xon-${version}.vsix`], { cwd: 'editor', stdio: 'inherit' });

/** The folders of the packages that went into a bundle. */
function packagesIn({ outputs }) {
  const folders = Object.values(outputs).flatMap((o) => Object.entries(o.inputs))
    .filter(([, { bytesInOutput }]) => bytesInOutput > 0)
    .map(([file]) => file.match(/^.*node_modules\/(?:@[^/]+\/)?[^/]+/)?.[0]);
  return [...new Set(folders.filter(Boolean))].sort();
}

/** What each package's license asks to pass on. A package without one stops the build. */
function notices(folders) {
  const parts = folders.map((folder) => {
    const { name, version } = JSON.parse(readFileSync(`${folder}/package.json`, 'utf8'));
    const files = readdirSync(folder).filter((f) => /^(licen[cs]e|notice|third-?party)/i.test(f)).sort();
    if (!files.some((f) => /^licen[cs]e/i.test(f))) throw new Error(`${name} has no license file`);
    const texts = files.map((f) => readFileSync(`${folder}/${f}`, 'utf8').replaceAll('\r\n', '\n').trim());
    return `${name} ${version}\n\n${texts.join('\n\n')}\n`;
  });
  const line = `\n${'-'.repeat(80)}\n\n`;
  return `The editor's side of this extension contains these packages.\n${line}${parts.join(line)}`;
}
