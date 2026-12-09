$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
Push-Location $projectRoot
try {
    & .\mvnw.cmd -q verify
    if ($LASTEXITCODE -ne 0) { throw 'Build or tests failed.' }
    Write-Host 'Harika URL Shortener: http://localhost:8080/swagger-ui/index.html'
    Write-Host 'Local data: data/harika.mv.db. Press Ctrl+C to stop.'
    & java -jar target\harika-url-shortener-1.0.0.jar
    if ($LASTEXITCODE -ne 0) { throw 'Application stopped with an error.' }
} finally { Pop-Location }
