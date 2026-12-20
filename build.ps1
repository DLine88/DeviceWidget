param([string]$Destination = "dist")
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$jdk = 'D:\Program Files\JDK17\jdk-17_windows-x64_bin\jdk-17.0.9'
if (Test-Path "$jdk\bin\jpackage.exe") { $env:JAVA_HOME = $jdk }
$maven = (Get-Command mvn.cmd -ErrorAction SilentlyContinue).Source
if (!$maven) { $maven = (Get-ChildItem "$env:USERPROFILE\.m2\wrapper\dists" -Filter mvn.cmd -Recurse | Select-Object -First 1).FullName }
if (Test-Path (Join-Path $Destination "DeviceWidget")) {
    $Destination = Join-Path $Destination (Get-Date -Format "yyyyMMdd-HHmmss-fff")
}
& $maven -B -ntp package
if ($LASTEXITCODE) { throw 'Maven build failed' }
& "$PSScriptRoot/buds/compile.ps1"
Copy-Item target\DeviceWidget.jar target\bundle
& "$env:JAVA_HOME\bin\jpackage.exe" --app-version 1.6.2 --icon icon.ico --type app-image --input target\bundle --name DeviceWidget --main-jar DeviceWidget.jar --main-class com.zhaojq.widget.Launcher --dest $Destination --add-modules java.desktop,java.logging,java.management,java.naming,jdk.unsupported,java.xml,jdk.charsets --java-options '-XX:TieredStopAtLevel=1' --java-options '-Xms24m' --java-options '-Xmx96m' --java-options '-XX:+UseSerialGC'
if ($LASTEXITCODE) { throw 'Packaging failed' }


Write-Host (Resolve-Path "$Destination\DeviceWidget\DeviceWidget.exe")




