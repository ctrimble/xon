/** Starts the language server for .xon files. Colors and brackets work without it. */
const { commands, window, workspace, Range } = require('vscode');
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
  context.subscriptions.push(commands.registerCommand('xon.toggleComment', toggleComment));
  await client.start();
};

/** VS Code's own command would take a comment on the line apart, instead of putting it in this one. */
async function toggleComment() {
  const editor = window.activeTextEditor;
  if (editor?.document.languageId !== 'xon') return;
  const { document, selection } = editor;
  const { code2ProtocolConverter: toServer, protocol2CodeConverter: toEditor } = client;
  const { version } = document;
  const { range, newText } = await client.sendRequest('xon/toggleComment', {
    textDocument: toServer.asTextDocumentIdentifier(document),
    range: toServer.asRange(new Range(selection.start, selection.end)),
  });
  if (document.version === version) await editor.edit((e) => e.replace(toEditor.asRange(range), newText));
}

exports.deactivate = async () => {
  watcher?.dispose();
  await client?.stop();
};
