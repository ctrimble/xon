/** Turns an XML file into the XON that git compares and shows. It is only ever for looking at. */
import { decodeXml, Indentation, MarkupError, readXml, XonWriter } from '../../js/xon.js';

/**
 * The bytes of an XML file as XON. A file that isn't well-formed stays XML, under a line that says
 * why, so that there is always something to compare. The layout never depends on the file, or one
 * edit could move every line. With `exact`, the whitespace that indents the XML is shown as well.
 */
export function shown(bytes, { exact = false } = {}) {
  if (bytes.length === 0) return '';
  try {
    const writer = new XonWriter();
    readXml(bytes, exact ? writer : new Indentation(writer, 'drop'));
    return writer.toString();
  } catch (e) {
    if (!(e instanceof MarkupError)) throw e;
    const place = e.line ? `line ${e.line}, column ${e.column}: ` : '';
    return `This XML is not well-formed, so it is shown as it is (${place}${e.message})\n\n`
      + asText(bytes);
  }
}

function asText(bytes) {
  try {
    return decodeXml(bytes).text;
  } catch (e) {
    if (!(e instanceof MarkupError)) throw e;
    return new TextDecoder().decode(bytes);
  }
}
