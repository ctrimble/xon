/** Starts the language server for .xon files. Colors and brackets work without it. */
const { workspace } = require('vscode');
const { LanguageClient, TransportKind } = require('vscode-languageclient/node');

let client;
let watcher;

exports.activate = async (context) => {
  const module = context.asAbsolutePath('dist/server.js');
  watcher = workspace.createFileSystemWatcher('**/.xonlint.json');
  client = new LanguageClient('xon', 'XON', {
    run: { module, transport: TransportKind.stdio },
    debug: { module, transport: TransportKind.stdio },
  }, {
    documentSelector: [{ language: 'xon' }],
    initializationOptions: { format: { spacing: workspace.getConfiguration('xon').get('format.spacing') } },
    synchronize: { configurationSection: 'xon', fileEvents: watcher },
  });
  await client.start();
};

exports.deactivate = async () => {
  watcher?.dispose();
  await client?.stop();
};
