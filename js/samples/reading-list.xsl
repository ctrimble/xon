<!-- Turns a reading list into a web page. -->
<xsl:stylesheet version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <xsl:output method="xml" omit-xml-declaration="yes"/>

  <xsl:template match="/list">
    <html>
      <head>
        <title>
          <xsl:value-of select="@name"/>
        </title>
      </head>
      <body>
        <h1>
          <xsl:value-of select="@name"/>
        </h1>
        <ul>
          <xsl:for-each select="book">
            <xsl:sort select="@pages" data-type="number"/>
            <li id="{@id}" class="book {@status}">
              <em>
                <xsl:value-of select="title"/>
              </em>
              <xsl:text> by </xsl:text>
              <xsl:value-of select="author"/>
              <xsl:choose>
                <xsl:when test="@pages &lt; 250">, a short one</xsl:when>
                <xsl:when test="@pages > 400">, a long one</xsl:when>
                <xsl:otherwise>, <xsl:value-of select="@pages"/> pages</xsl:otherwise>
              </xsl:choose>
              <xsl:apply-templates select="note"/>
            </li>
          </xsl:for-each>
        </ul>
      </body>
    </html>
  </xsl:template>

  <xsl:template match="note">
    <p>
      <xsl:apply-templates/>
    </p>
  </xsl:template>
  <xsl:template match="em">
    <strong>
      <xsl:apply-templates/>
    </strong>
  </xsl:template>
</xsl:stylesheet>
