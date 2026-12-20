using namespace Microsoft.CodeAnalysis
using namespace Microsoft.CodeAnalysis.CSharp
$ErrorActionPreference='Stop'
$runtime=Get-ChildItem "$env:ProgramFiles/dotnet/shared/Microsoft.NETCore.App" -Directory | Where-Object Name -Match '^7\.' | Sort-Object {[version]$_.Name} -Descending | Select-Object -First 1
if (!$runtime) {throw 'Missing .NET 7 build references'}
$dest=New-Item -ItemType Directory -Force "$PSScriptRoot/../target/bundle/buds"
[SyntaxTree[]]$trees=Get-ChildItem $PSScriptRoot -Recurse -Filter '*.cs' | ForEach-Object { [CSharpSyntaxTree]::ParseText([IO.File]::ReadAllText($_.FullName)).WithFilePath($_.Name) }
[MetadataReference[]]$refs=Get-ChildItem $runtime.FullName -Filter '*.dll' | Where-Object Name -Match '^(System\.|Microsoft.Win32.Primitives|netstandard|mscorlib)' | Where-Object Name -NotMatch 'Native.dll' | ForEach-Object { [MetadataReference]::CreateFromFile($_.FullName) }
$opts=[CSharpCompilationOptions]::new([OutputKind]::ConsoleApplication)
$comp=[CSharpCompilation]::Create('BudsReader',$trees,$refs,$opts)
$stream=[IO.File]::Create("$dest/BudsReader.dll")
try { $result=$comp.Emit($stream) } finally { $stream.Dispose() }
if (!$result.Success) {throw ($result.Diagnostics.Where({$_.Severity -eq 'Error'}) -join "`n")}
'{"runtimeOptions":{"tfm":"net7.0","rollForward":"Major","framework":{"name":"Microsoft.NETCore.App","version":"7.0.0"}}}' | Set-Content "$dest/BudsReader.runtimeconfig.json"
Copy-Item -Path "$PSScriptRoot/*" -Destination $dest -Recurse -Force

