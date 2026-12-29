import com.xiantrimble.xon.XonReader;
import java.io.StringWriter;
import java.nio.file.Path;
import javax.xml.transform.Source;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import org.xml.sax.InputSource;

/**
 * Runs a stylesheet over a document with the JDK's own XSLT processor. A file whose name ends in
 * .xon is read as XON, and any other as XML: Transform STYLESHEET DOCUMENT
 */
final class Transform {

  public static void main(String[] args) throws Exception {
    StringWriter result = new StringWriter();
    TransformerFactory.newDefaultInstance().newTransformer(source(args[0]))
        .transform(source(args[1]), new StreamResult(result));
    System.out.write(result.toString().getBytes("UTF-8"));
    System.out.println();
  }

  private static Source source(String file) {
    String uri = Path.of(file).toUri().toString();
    return file.endsWith(".xon")
        ? new SAXSource(new XonReader(), new InputSource(uri)) : new StreamSource(uri);
  }
}
