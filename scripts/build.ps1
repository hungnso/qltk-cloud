$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$Root = Split-Path -Parent $ScriptDir
$CommonSrc = Join-Path $Root 'src\common'
$HubSrc = Join-Path $Root 'src\hub'
$AgentSrc = Join-Path $Root 'src\agent'
$WebSrc = Join-Path $Root 'src\web'
$TestSrc = Join-Path $Root 'tests'

$BuildDir = Join-Path $Root 'build'
$CommonCls = Join-Path $BuildDir 'common-classes'
$HubCls = Join-Path $BuildDir 'hub-classes'
$AgentCls = Join-Path $BuildDir 'agent-classes'
$TestCls = Join-Path $BuildDir 'test-classes'

$DistDir = Join-Path $Root 'dist'
$HubDist = Join-Path $DistDir 'hub'
$AgentDist = Join-Path $DistDir 'agent'
$HubJar = Join-Path $HubDist 'qltk-hub.jar'
$AgentJar = Join-Path $AgentDist 'qltk-agent.jar'

$Javac = (Get-Command javac -ErrorAction Stop).Source
$JarTool = (Get-Command jar -ErrorAction Stop).Source
$Java = (Get-Command java -ErrorAction Stop).Source

Write-Host "=== 1. Clean build & dist ==="
Remove-Item $BuildDir, $DistDir -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $CommonCls, $HubCls, $AgentCls, $TestCls, $HubDist, $AgentDist -Force | Out-Null

Write-Host "=== 2. Compile common/ (Java 8) ==="
$CommonFiles = @(Get-ChildItem $CommonSrc -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
& $Javac --release 8 -encoding UTF-8 -d $CommonCls @CommonFiles
if ($LASTEXITCODE -ne 0) { throw "javac common failed" }

Write-Host "=== 3. Compile hub/ (Java 8) ==="
$HubFiles = @(Get-ChildItem $HubSrc -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
& $Javac --release 8 -encoding UTF-8 -cp $CommonCls -d $HubCls @HubFiles
if ($LASTEXITCODE -ne 0) { throw "javac hub failed" }

Write-Host "=== 4. Compile agent/ (Java 8) ==="
$AgentFiles = @(Get-ChildItem $AgentSrc -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
& $Javac --release 8 -encoding UTF-8 -cp $CommonCls -d $AgentCls @AgentFiles
if ($LASTEXITCODE -ne 0) { throw "javac agent failed" }

Write-Host "=== 5. Package qltk-hub.jar (common + hub + web/) ==="
$HubStage = Join-Path $BuildDir 'hub-stage'
New-Item -ItemType Directory -Path (Join-Path $HubStage 'web') -Force | Out-Null
Copy-Item "$CommonCls\*" $HubStage -Recurse -Force
Copy-Item "$HubCls\*" $HubStage -Recurse -Force
Copy-Item "$WebSrc\*" (Join-Path $HubStage 'web') -Recurse -Force
$HubMf = Join-Path $BuildDir 'HUB.MF'
Set-Content $HubMf "Manifest-Version: 1.0`nMain-Class: qltkcloud.hub.HubMain`n" -Encoding ASCII
& $JarTool cfm $HubJar $HubMf -C $HubStage .
if ($LASTEXITCODE -ne 0) { throw "jar hub failed" }

Write-Host "=== 6. Package qltk-agent.jar (common + agent) ==="
$AgentStage = Join-Path $BuildDir 'agent-stage'
New-Item -ItemType Directory -Path $AgentStage -Force | Out-Null
Copy-Item "$CommonCls\*" $AgentStage -Recurse -Force
Copy-Item "$AgentCls\*" $AgentStage -Recurse -Force
$AgentMf = Join-Path $BuildDir 'AGENT.MF'
Set-Content $AgentMf "Manifest-Version: 1.0`nMain-Class: qltkcloud.agent.AgentMain`n" -Encoding ASCII
& $JarTool cfm $AgentJar $AgentMf -C $AgentStage .
if ($LASTEXITCODE -ne 0) { throw "jar agent failed" }

Write-Host "=== 7. Copy LF-normalized scripts to dist/hub & dist/agent ==="
function Copy-LF([string]$src, [string]$dst) {
    $txt = [IO.File]::ReadAllText($src, [Text.UTF8Encoding]::new($false))
    [IO.File]::WriteAllText($dst, ($txt -replace "`r`n", "`n"), [Text.UTF8Encoding]::new($false))
}
Copy-LF (Join-Path $ScriptDir 'hub\setup_hub_ubuntu.sh') (Join-Path $HubDist 'setup_hub_ubuntu.sh')
Copy-LF (Join-Path $ScriptDir 'hub\run_hub.sh') (Join-Path $HubDist 'run_hub.sh')
Copy-LF (Join-Path $ScriptDir 'hub\qltk-hub.service') (Join-Path $HubDist 'qltk-hub.service')
Copy-Item (Join-Path $ScriptDir 'hub\run_hub_windows.bat') (Join-Path $HubDist 'run_hub_windows.bat') -Force

Copy-LF (Join-Path $ScriptDir 'agent\setup_agent_ubuntu.sh') (Join-Path $AgentDist 'setup_agent_ubuntu.sh')
Copy-LF (Join-Path $ScriptDir 'agent\run_agent_ubuntu.sh') (Join-Path $AgentDist 'run_agent_ubuntu.sh')
Copy-LF (Join-Path $ScriptDir 'agent\qltk-agent.service') (Join-Path $AgentDist 'qltk-agent.service')
Copy-Item (Join-Path $ScriptDir 'agent\run_agent_windows.bat') (Join-Path $AgentDist 'run_agent_windows.bat') -Force

Write-Host "=== 8. Compile & run E2E Hub <-> Multi-Agent tests ==="
$TestFiles = @(Get-ChildItem $TestSrc -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$TestCpBuild = "$HubJar;$AgentJar"
& $Javac --release 8 -encoding UTF-8 -cp $TestCpBuild -d $TestCls @TestFiles
if ($LASTEXITCODE -ne 0) { throw "javac tests failed" }

& $Java "-Dfile.encoding=UTF-8" "-Dqltk.agent.jar=$AgentJar" -cp "$HubJar;$AgentJar;$TestCls" QltkCloudTests
if ($LASTEXITCODE -ne 0) { throw "QltkCloudTests failed" }

Write-Host "=== BUILD & TESTS PASSED ==="
Write-Host "Hub JAR:   $HubJar"
Write-Host "Agent JAR: $AgentJar"
