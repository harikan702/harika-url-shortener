$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$mavenVersion = '3.9.9'
$maven = Join-Path $projectRoot ".tools\apache-maven-$mavenVersion\bin\mvn.cmd"
if (-not (Test-Path -LiteralPath $maven)) {
    $toolsDir = Join-Path $projectRoot '.tools'
    New-Item -ItemType Directory -Force -Path $toolsDir | Out-Null
    $archive = Join-Path $toolsDir 'maven.zip'
    $url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$mavenVersion/apache-maven-$mavenVersion-bin.zip"
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $archive
    $expected = (Invoke-WebRequest -UseBasicParsing -Uri "$url.sha512").Content.Trim().Split(' ')[0]
    $actual = (Get-FileHash -Algorithm SHA512 -LiteralPath $archive).Hash
    if ($actual -ne $expected) { throw 'Maven archive checksum mismatch.' }
    Expand-Archive -LiteralPath $archive -DestinationPath $toolsDir -Force
    Remove-Item -LiteralPath $archive
}
Push-Location $projectRoot
try {
    & $maven "-Dmaven.repo.local=$projectRoot\.m2" @args
    $result = $LASTEXITCODE
} finally { Pop-Location }
exit $result
