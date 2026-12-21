# Optional local toolchain for Windows x64. No system installation.
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
$dir=Join-Path (Split-Path $PSScriptRoot) '.tools'
[IO.Directory]::CreateDirectory($dir) | Out-Null
function Expand-VerifiedTool([string]$url,[string]$hash,[string]$file) {
    $path=Join-Path $dir $file
    if(!(Test-Path -LiteralPath $path)){Invoke-WebRequest $url -OutFile $path -TimeoutSec 600}
    if((Get-FileHash -LiteralPath $path).Hash -ne $hash){throw "Unexpected checksum: $file"}
    Expand-Archive -LiteralPath $path -DestinationPath $dir -Force
}
if(!$env:JAVA_HOME -and !(Test-Path "$dir\jdk-17*\bin\javac.exe")){
    $pkg=(Invoke-RestMethod 'https://api.adoptium.net/v3/assets/latest/17/hotspot?architecture=x64&image_type=jdk&os=windows')[0].binary.package
    if($pkg.link -notlike 'https://github.com/adoptium/temurin17-binaries/*'){throw 'Unexpected JDK source'}
    Expand-VerifiedTool $pkg.link $pkg.checksum 'openjdk.zip'
}
if(!$env:ANDROID_HOME){
    $base='https://dl.google.com/android/repository'
    if(!(Test-Path "$dir\android-15\aapt2.exe")){
        Expand-VerifiedTool "$base/build-tools_r35_windows.zip" '5753C679A1B90BCF6FBC9945A2CE39DFB9E74F1DF0831A1E1866AE5B594326F0' 'build.zip'
    }
    if(!(Test-Path "$dir\android-35\android.jar")){
        Expand-VerifiedTool "$base/platform-35_r02.zip" '0988CACAD01B38A18A47BAC14A0695F246BC76C1B06C0EEB8EB0DC825AB0C8E0' 'android.zip'
    }
}
