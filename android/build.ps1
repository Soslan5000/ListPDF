$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
Set-Location $PSScriptRoot
$root=Split-Path $PSScriptRoot
$t="$root\.tools"
$jdk=if ($env:JAVA_HOME) {$env:JAVA_HOME} else {(Get-Item "$t\jdk-17*\bin\java.exe").Directory.Parent.FullName}
$bt=if ($env:ANDROID_HOME) {"$env:ANDROID_HOME\build-tools\35.0.0"} else {"$t\android-15"}
$platform=if ($env:ANDROID_HOME) {"$env:ANDROID_HOME\platforms\android-35\android.jar"} else {"$t\android-35\android.jar"}
$b="$PSScriptRoot\build"
$box="$b\pdfbox"
$out="$root\dist\ListPDF-Android.apk"
$sign="$root\.signing"
$store="$sign\reader.p12"
function Invoke-Checked($exe) {
    & $exe @args
    if ($LASTEXITCODE) {throw "Failed: $exe ($LASTEXITCODE)"}
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($path in @($t,$sign,"$root\dist",$b)) { [IO.Directory]::CreateDirectory($path) | Out-Null }
foreach ($path in @("$b\classes","$b\dex",$box)) {
    if (Test-Path -LiteralPath $path) {
        $dir=Get-Item -LiteralPath $path -Force
        if ($dir.Parent.FullName -ne $b -or ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint)) {throw 'Unexpected build path'}
        Remove-Item -LiteralPath $dir.FullName -Recurse -Force
    }
}
[IO.Directory]::CreateDirectory("$b\classes") | Out-Null
[IO.Directory]::CreateDirectory("$b\dex") | Out-Null
if (!(Test-Path "$t\pdfbox.aar")) {
    Invoke-WebRequest 'https://repo.maven.apache.org/maven2/com/tom-roush/pdfbox-android/2.0.27.0/pdfbox-android-2.0.27.0.aar' -OutFile "$t\pdfbox.aar"
}
if ((Get-FileHash "$t\pdfbox.aar").Hash -ne '30277F879CFD571DB2A137582C95516A0D4EA6778E945519BC58CA93D57D88C7') {throw 'Unexpected PDFBox checksum'}
[IO.Compression.ZipFile]::ExtractToDirectory("$t\pdfbox.aar",$box)
Copy-Item -LiteralPath assets\notices -Destination "$box\assets" -Recurse
Invoke-Checked "$bt\aapt2.exe" compile --dir res -o "$b\res.zip"
Invoke-Checked "$bt\aapt2.exe" link -o "$b\base.apk" --manifest AndroidManifest.xml -I $platform "$b\res.zip"
$files=(Get-ChildItem src -Filter *.java -Recurse).FullName
Invoke-Checked "$jdk\bin\javac.exe" -encoding UTF-8 --release 8 -classpath "$platform;$box\classes.jar" -d "$b\classes" @files
Invoke-Checked "$jdk\bin\jar.exe" cf "$b\app.jar" -C "$b\classes" .
Invoke-Checked "$jdk\bin\java.exe" -Xmx384m -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $platform --output "$b\dex" "$b\app.jar" "$box\classes.jar"
$zip=[IO.Compression.ZipFile]::Open("$b\base.apk",'Update')
try {
    # APK asset paths must always use forward slashes, even on Windows.
    foreach ($asset in Get-ChildItem "$box\assets" -File -Recurse) {
        $entry=$asset.FullName.Substring($box.Length+1).Replace('\','/')
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$asset.FullName,$entry) | Out-Null
    }
    foreach($file in Get-ChildItem "$b\dex\*.dex") {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$file.FullName,$file.Name) | Out-Null
    }
} finally {$zip.Dispose()}
Invoke-Checked "$bt\zipalign.exe" -f 4 "$b\base.apk" "$b\aligned.apk"
try {
    if (!(Test-Path $store) -and !(Test-Path "$sign\password.secret")) {
        $bytes=New-Object byte[] 32
        [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
        $pass=ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
        ConvertFrom-SecureString $pass | Set-Content "$sign\password.secret"
    }
    $pass=Get-Content "$sign\password.secret" | ConvertTo-SecureString
    $env:LISTPDF_STORE_PASS=([Net.NetworkCredential]::new('key',$pass)).Password
    if (!(Test-Path $store)) {
        Invoke-Checked "$jdk\bin\keytool.exe" -genkeypair -keystore $store -storetype PKCS12 '-storepass:env' LISTPDF_STORE_PASS '-keypass:env' LISTPDF_STORE_PASS -alias listpdf -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=List PDF"
    }
    Invoke-Checked "$jdk\bin\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks $store --ks-key-alias listpdf --ks-pass env:LISTPDF_STORE_PASS --out $out "$b\aligned.apk"
} finally {Remove-Item Env:LISTPDF_STORE_PASS -ErrorAction SilentlyContinue}
Invoke-Checked "$jdk\bin\java.exe" -jar "$bt\lib\apksigner.jar" verify --verbose --print-certs $out
Invoke-Checked "$bt\zipalign.exe" -c 4 $out
Invoke-Checked "$bt\aapt2.exe" dump badging $out | Select-String 'package:|sdkVersion|targetSdkVersion|launchable-activity|uses-permission'
Get-FileHash $out


