$fx = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = @("/r:$fx\System.Runtime.dll","/r:$fx\System.Runtime.InteropServices.WindowsRuntime.dll","/r:$fx\System.Runtime.WindowsRuntime.dll")
foreach ($m in 'Foundation','Media','Globalization','Graphics','Storage') {
    $refs += "/r:$env:WINDIR\System32\WinMetadata\Windows.$m.winmd"
}
Push-Location $PSScriptRoot
try {
    & "$fx\csc.exe" /nologo /utf8output /codepage:65001 /optimize+ /platform:x64 @refs /target:winexe /win32manifest:app.manifest /win32icon:book.ico /out:..\ListPDF.exe *.cs
    if ($LASTEXITCODE) { throw 'Build failed' }
} finally { Pop-Location }
