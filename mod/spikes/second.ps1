# Question 4 on Windows: starts a second game from the launch text of the first (see second.sh) and reports its memory.
#   second.ps1 <launch.txt> <run name> <heap> [-Dspike.x=y ...]
param([string]$Text, [string]$Name, [string]$Heap, [Parameter(ValueFromRemainingArguments)][string[]]$Rest)
$here = Split-Path -Parent $PSCommandPath; $out = "$here\build\out\$Name"; $dir = "$here\build\run\$Name"
New-Item -ItemType Directory -Force $out, $dir | Out-Null
[IO.File]::WriteAllText("$dir\options.txt", "soundCategory_master:0.0`npauseOnLostFocus:false`nonboardAccessibility:false`nenableVsync:false`nmaxFps:260`nrenderDistance:8`n")
$lines = [IO.File]::ReadAllLines((Resolve-Path $Text)); $java = $lines[0]; $a = @(); $skip = $false
foreach ($l in $lines[1..($lines.Length - 1)]) {
  if ($skip) { $skip = $false; continue }
  if ($l -like '-Xmx*' -or $l -like '-Dspike.*') { continue }
  if ($l -in '--gameDir', '--graphicsBackend') { $skip = $true; continue }
  if ($l -like '*KnotClient') { $a += "-Xmx$Heap", "-Dspike.out=$out"; $a += $Rest }
  $a += $l
}
$a += '--gameDir', $dir, '--graphicsBackend', 'VULKAN', '--accessToken', 'none'
[IO.File]::WriteAllLines("$out\args.txt", ($a | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), [Text.Encoding]::ASCII)
$env:SDL_VIDEO_DRIVER = 'offscreen'
$p = Start-Process -PassThru -NoNewWindow -FilePath $java -ArgumentList "@$out\args.txt" -RedirectStandardOutput "$out\log.txt" -RedirectStandardError "$out\err.txt"
[long]$ws = 0; [long]$priv = 0; $t = Get-Date
while (-not $p.HasExited) {
  if (((Get-Date) - $t).TotalSeconds -gt 90) { $p.Kill(); 'stopped after 90 s' }
  $p.Refresh(); if (-not $p.HasExited) { $ws = [Math]::Max($ws, [long]$p.WorkingSet64); $priv = [Math]::Max($priv, [long]$p.PrivateMemorySize64) }; Start-Sleep -Milliseconds 200
}
Get-Content "$out\log.txt" | Select-String 'SPIKE|Exception|Created window|crash'
"SECOND $Name heap=$Heap peak working set $([int]($ws/1MB)) MB, peak private $([int]($priv/1MB)) MB"
