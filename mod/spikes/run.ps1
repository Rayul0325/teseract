# The same as run.sh, for a Windows PC with nobody at the screen: SDL's offscreen driver, no window anywhere.
#   run.ps1 <run name> <heap> <none|shadermods|shader> [-Dspike.x=y ...]
# First: gradlew.bat --offline -PnoShaderMods -p mod/spikes/game writeLaunch   (offline: nothing is ever fetched on these PCs)
param([string]$Name, [string]$Heap, [string]$Kind, [Parameter(ValueFromRemainingArguments)][string[]]$Rest)
$here = Split-Path -Parent $PSCommandPath
$out = "$here\build\out\$Name"; $dir = "$here\build\run\$Name"
New-Item -ItemType Directory -Force $out, "$dir\config", "$dir\shaderpacks" | Out-Null
$ascii = [Text.Encoding]::ASCII
[IO.File]::WriteAllText("$dir\options.txt", "soundCategory_master:0.0`npauseOnLostFocus:false`nonboardAccessibility:false`nenableVsync:false`nmaxFps:260`nrenderDistance:8`nsimulationDistance:6`nskipMultiplayerWarning:true`n", $ascii)
$a = @("-Xmx$Heap", '-Dfabric.development=true', '-Dfabric.defaultModDistributionNamespace=official', '-Dlog4j2.formatMsgNoLookups=true', '--enable-native-access=ALL-UNNAMED', "-Dspike.out=$out")
if ($Kind -ne 'none') { $a += '-Dfabric.addMods=' + ((Get-ChildItem "$here\build\shadermods\*.jar").FullName -join ';') }
if ($Kind -eq 'shader') {
  $zip = Get-Item "$here\build\packs\*.zip"; Copy-Item $zip "$dir\shaderpacks\"
  [IO.File]::WriteAllText("$dir\config\iris.properties", "enableShaders=true`nshaderPack=$($zip.Name)`n", $ascii)
} else { [IO.File]::WriteAllText("$dir\config\iris.properties", "enableShaders=false`n", $ascii) }
$a += $Rest
$index = (Get-ChildItem "$env:GRADLE_USER_HOME\caches\fabric-loom\assets\indexes\26.4.1*.json" | Select-Object -First 1).BaseName
$a += @('-cp', [IO.File]::ReadAllText("$here\game\build\launch\classpath"), 'net.fabricmc.loader.impl.launch.knot.KnotClient', '--gameDir', $dir, '--assetsDir', "$env:GRADLE_USER_HOME\caches\fabric-loom\assets",
  '--assetIndex', $index, '--version', '26.4.1', '--accessToken', 'none', '--username', 'SpikeTest', '--offlineDeveloperMode', '--graphicsBackend', 'VULKAN')
# The class path is too long for a Windows command line, so Java reads the arguments from a file.
[IO.File]::WriteAllLines("$out\args.txt", ($a | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), $ascii)
$env:SDL_VIDEO_DRIVER = 'offscreen'
& "$env:JAVA_HOME\bin\java.exe" "@$out\args.txt"
exit $LASTEXITCODE
