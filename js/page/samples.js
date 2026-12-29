import { readFileSync } from 'node:fs';

const file = (name) => readFileSync(new URL('../samples/' + name, import.meta.url), 'utf8');

/** The documents that the page offers. The side is the one that the text belongs on. */
export default [
  {
    title: 'a Maven project',
    side: 'xml',
    text: `<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example</groupId>
  <artifactId>greenhouse</artifactId>
  <version>1.0-SNAPSHOT</version>

  <properties>
    <maven.compiler.release>21</maven.compiler.release>
  </properties>

  <dependencies>
    <!-- Only the tests need this. -->
    <dependency>
      <groupId>org.junit.jupiter</groupId>
      <artifactId>junit-jupiter</artifactId>
      <version>5.14.4</version>
      <scope>test</scope>
    </dependency>
  </dependencies>
</project>
`,
  },
  {
    title: 'a book that uses every feature',
    side: 'xml',
    text: `<?xml version="1.0" encoding="UTF-8"?>
<!-- before the doctype -->
<!DOCTYPE book SYSTEM "book.dtd" [
  <!ELEMENT book (title, para+)>
  <!ELEMENT para (#PCDATA | em | img)*>
  <!ATTLIST book lang CDATA "en" id ID #IMPLIED>
  <!ATTLIST img src ENTITY #REQUIRED align (left|right) "left">
  <!NOTATION png PUBLIC "-//EX//PNG" "image/png">
  <!ENTITY logo SYSTEM "logo.png" NDATA png>
  <!ENTITY company "Acme &amp; &quot;Sons&quot; 100&#37;">
  <!ENTITY chapter2 SYSTEM "chapter2.xml">
  <?editor keep-open?>
  <!-- inside the doctype -->
]>
<?xml-stylesheet type="text/xsl" href="book.xsl"?>
<book z="1" xmlns:x="urn:x" id="b1" a="2" xmlns="urn:book" x:m="3">
  <title>Brackets &lt; end tags</title>
  <para>Hello <em>world</em>! From &company;. <!-- **/*.java --> She said "C:\\dir"&#13;<![CDATA[<raw/>]]></para>
  &chapter2;
  <para><img src="logo"/></para>
  <x:empty xmlns:x="urn:other" note="line&#10;two	tab"/>
</book>
`,
  },
  {
    title: 'the idea it began with',
    side: 'xon',
    text: `ns:name attr1="" ns2:attr2="" xmlns:ns="urn:a" xmlns:ns2="urn:b" [
  ns:child1
  ns:child2
]
`,
  },
  { title: 'an XSLT stylesheet', side: 'xon', text: file('reading-list.xsl.xon') },
  { title: 'the reading list it turns into a page', side: 'xon', text: file('reading-list.xon') },
  {
    title: 'an SVG drawing, all attributes',
    side: 'xml',
    text: `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">
  <title>A pot plant</title>
  <path
    d="M24 30c0-10-5-15-14-16 0 10 5 15 14 16z"
    fill="#4c8c4a"
  />
  <path
    d="M24 28c0-12 5-18 15-19 0 12-5 18-15 19z"
    fill="#6bab5e"
  />
  <path d="M14 30h20l-3 14H17z" fill="#c8371e"/>
</svg>
`,
  },
  {
    title: 'a paragraph with mixed text',
    side: 'xml',
    text: `<p xmlns="http://www.w3.org/1999/xhtml">The <em>quick</em> brown
fox, <strong>very</strong><em>quickly</em>, said: "a &lt; b".<br/>
Then it stopped.</p>
`,
  },
  {
    title: 'a recipe laid out by hand',
    side: 'xon',
    text: `recipe name="Pancakes" serves="4" [

  need [ flour [ "250 g" ]   milk [ "500 ml" ]
         eggs [ "2" ]        salt [ "a pinch" ] ]   // weigh the flour

  do [ mix [ "everything until smooth" ]
       rest [ "20 minutes" ]
       fry [ "until " b [ "golden" ] " on both sides" ] ]

  /* Change a line above. The others stay where you put them. */
]
`,
  },
];
