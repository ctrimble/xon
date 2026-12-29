<xsl:stylesheet
    version="1.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
  <xsl:template match="/stars">
    <ul>
      <xsl:for-each select="star">
        <xsl:sort select="@magnitude" data-type="number"/>
        <li id="{@id}">
          <xsl:value-of select="name"/>
          <xsl:text> in </xsl:text>
          <xsl:value-of select="in"/>
        </li>
      </xsl:for-each>
    </ul>
  </xsl:template>
</xsl:stylesheet>
