<#--
  The single HTML page. FreeMarker renders the shell, with the build version and the Vite assets
  (see ViteManifest), and the Vue app in src/main/webapp mounts on #app and takes it from there.
  Settings the app needs go on #app as data attributes, which FreeMarker HTML-escapes.
-->
<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Kona DNS</title>
  <link rel="icon" href="data:image/svg+xml,%3Csvg xmlns=%22http://www.w3.org/2000/svg%22 viewBox=%220 0 100 100%22%3E%3Ctext y=%22.9em%22 font-size=%2290%22%3E🌺%3C/text%3E%3C/svg%3E">
  <#list vite.styles as style>
  <link rel="stylesheet" href="${style}">
  </#list>
  <#list vite.preloads as preload>
  <link rel="modulepreload" href="${preload}">
  </#list>
  <#list vite.scripts as script>
  <script type="module" src="${script}"></script>
  </#list>
</head>
<body>
<div id="app" data-context-path="${contextPath}" data-version="${buildVersion.getVersion()}" data-build-number="${buildVersion.getBuildNumber()}">
  <#if vite.error??>
  <p style="font-family: sans-serif; margin: 2rem;">${vite.error}</p>
  <#else>
  <noscript><p style="font-family: sans-serif; margin: 2rem;">Kona's pages need JavaScript. The same data is in the JSON API: <a href="${contextPath}/api/v1/overview">api/v1/overview</a>.</p></noscript>
  </#if>
</div>
</body>
</html>
