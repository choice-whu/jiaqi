param([int]$Port = 18742)
$ErrorActionPreference = 'Stop'
$server = Join-Path $PSScriptRoot '../server/target/jiaqi-1.0.0.jar'
if (-not (Test-Path -LiteralPath $server)) { throw 'Build server first with mvn -f server/pom.xml verify' }
$env:SERVER_ADDRESS = '127.0.0.1'
$env:COOKIE_SECURE = 'false'
$env:PORT = "$Port"
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:JIAQI_ROLE = 'all'
$env:DB_URL = 'jdbc:h2:file:./artifacts/agent/data-store/agent;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE'
$env:DB_USER = 'sa'
$env:DB_PASSWORD = ''
. "$PSScriptRoot/Import-JiaqiProviders.ps1"
Push-Location -LiteralPath "$PSScriptRoot/.."
try {
    java -jar $server
} finally {
    Pop-Location
}
