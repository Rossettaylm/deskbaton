param(
    [Parameter(Mandatory)]
    [ValidateSet('status','build','deploy','install','verify','verify-bin','restart','test','logs','show','screenshot','hide','rollback','stop','live','arm','watch','stop-watch')]
    [string]$Action,
    [ValidateSet('handoff','devices','local')]
    [string]$Tab = 'handoff',
    [ValidatePattern('^(none|[0-9a-f]{64})$')]
    [string]$Digest = 'none',
    [int]$WatchId
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$root = $PSScriptRoot
$lab = Join-Path $env:APPDATA 'DeskBaton\lab'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$taskName = 'DeskBaton-Lab-' + $identity.User.Value
$slots = Join-Path $root 'slots'
$marker = Join-Path $root 'current.txt'
$names = @('deskbaton-cli.exe','deskbaton-gui.exe','deskbaton.exe')

function Get-LabProcess([string]$Slot) {
    $expected = Join-Path $Slot 'deskbaton-gui.exe'
    Get-Process -Name deskbaton-gui -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -eq $expected }
}

function Invoke-LabCommand([string]$Slot, [string[]]$Commands) {
    $cli = Join-Path $Slot 'deskbaton-cli.exe'
    $output = & $cli debug --lab @Commands
    if ($LASTEXITCODE -ne 0) { throw "调试命令失败 $Commands" }
    $output | ConvertFrom-Json
}

function Get-LabStatus([string]$Slot) {
    $process = Get-LabProcess $Slot
    if (-not $process -or $process.SessionId -eq 0) { throw '开发面板未在桌面运行' }
    $desktop = Get-Process -Name explorer -ErrorAction SilentlyContinue |
        Where-Object { $_.SessionId -eq $process.SessionId }
    if (-not $desktop) { throw '未找到对应的 Windows 登录桌面' }
    $state = Invoke-LabCommand $Slot @('status')
    if (-not $state.lab -or $state.pid -ne $process.Id) { throw '调试实例与开发面板不匹配' }
    $state
}

function Stop-LabPanel([string]$Slot) {
    $process = Get-LabProcess $Slot
    if (-not $process) { return }
    Get-LabStatus $Slot | Out-Null
    Invoke-LabCommand $Slot @('quit') | Out-Null
    if (-not $process.WaitForExit(12000)) { throw '开发面板未能正常退出' }
}

function Start-LabPanel([string]$Slot) {
    $exe = Join-Path $Slot 'deskbaton-gui.exe'
    $existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
    if ($existing -and ($existing.Actions.Count -ne 1 -or
        $existing.Actions[0].Execute -notin @((Join-Path $slots 'A\deskbaton-gui.exe'),(Join-Path $slots 'B\deskbaton-gui.exe')) -or
        $existing.Actions[0].Arguments -notin @('--lab','--lab --watch-ui'))) {
        throw '同名任务不属于开发面板，已停止操作'
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(6)
    while ($existing -and $existing.State -eq 'Running') {
        if ([DateTime]::UtcNow -gt $deadline) { throw '旧的测试任务仍在运行' }
        Start-Sleep -Milliseconds 250
        $existing = Get-ScheduledTask -TaskName $taskName
    }
    $flags = if ($Action -eq 'watch') { '--lab --watch-ui' } else { '--lab' }
    $launch = New-ScheduledTaskAction -Execute $exe -WorkingDirectory $Slot -Argument $flags
    $principal = New-ScheduledTaskPrincipal -UserId $identity.Name -LogonType Interactive -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero)
    Register-ScheduledTask -TaskName $taskName -Action $launch -Principal $principal -Settings $settings -Force | Out-Null
    Start-ScheduledTask -TaskName $taskName
    $deadline = [DateTime]::UtcNow.AddSeconds(35)
    do {
        Start-Sleep -Milliseconds 400
        if ((Get-LabProcess $Slot) -and (Test-Path (Join-Path $lab 'active'))) {
            $state = Get-LabStatus $Slot
            if ($state.peers.Count -eq 1 -and $state.peers[0].online -and $state.state.state -eq 'holding') {
                return $state
            }
        }
    } while ([DateTime]::UtcNow -lt $deadline)
    $code = (Get-ScheduledTaskInfo -TaskName $taskName).LastTaskResult
    throw "启动开发面板超时，请确认 Windows 已登录并检查测试日志。任务结果 $code"
}

function Expand-LabBundle {
    if ($Digest -eq 'none') { throw '缺少上传包的 SHA-256' }
    $archive = Join-Path $root "$Digest.tar"
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $Digest) {
        throw '上传包 SHA-256 不一致'
    }
    $stage = Join-Path $root ('input-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $stage | Out-Null
    & tar.exe -xf $archive -C $stage
    if ($LASTEXITCODE -ne 0) { throw '解包失败' }
    Remove-Item -LiteralPath $archive
    $stage
}

function Build-LabPanel([string]$Source) {
    $env:CARGO_TARGET_DIR = Join-Path $root 'target'
    $env:CARGO_PROFILE_DEV_DEBUG = '0'
    $cache = Join-Path $root 'cargo-home'
    if (Test-Path (Join-Path $cache 'registry')) { $env:CARGO_HOME = $cache }
    $compiler = & rustup.exe which --toolchain stable rustc
    if ($LASTEXITCODE -ne 0) { throw '需要 Windows stable MSVC 工具链' }
    $toolchain = Split-Path -Parent $compiler
    $env:Path = "$toolchain;$env:Path"
    $env:RUSTC = $compiler
    Push-Location $Source
    try {
        & (Join-Path $toolchain 'cargo.exe') build --locked -p baton-gui -p baton-cli -p baton-agent
        if ($LASTEXITCODE -ne 0) { throw 'Windows 编译失败，检查 rustup toolchain list 或改用 CI 产物' }
    } finally {
        Pop-Location
    }
}

function Test-LabPanel([string]$Slot) {
    Get-LabStatus $Slot | Out-Null
    $result = Invoke-LabCommand $Slot @('test')
    if (-not ($result.roundtrip -and $result.clipboard -and $result.file -and $result.pairing)) {
        throw '回环测试未通过'
    }
    try {
        foreach ($page in @('handoff','devices','local')) {
            $view = Invoke-LabCommand $Slot @('show',$page)
            if (-not $view.visible -or $view.tab -ne $page) { throw "面板未显示 $page" }
        }
    } finally {
        Invoke-LabCommand $Slot @('hide') | Out-Null
    }
    $after = Get-LabStatus $Slot
    if ($after.state.state -ne 'holding' -or -not $after.peers[0].online) { throw '回归后持棒或连接异常' }
    $result | Add-Member -NotePropertyName views -NotePropertyValue 3
    $sender = Join-Path $Slot 'deskbaton.exe'
    if (Test-Path $sender) {
        $peers = & $sender --lab devices --json | ConvertFrom-Json
        if ($LASTEXITCODE -or $peers.name -ne 'Lab-Peer') { throw '设备列表异常' }
        $fixture = Join-Path $Slot ('发送 样本-' + [guid]::NewGuid().ToString('N') + '.txt')
        try {
            Set-Content -LiteralPath $fixture -Value 'DeskBaton CLI' -Encoding UTF8
            & $sender --lab send --to Lab-Peer --wait -- $fixture | Out-Null
            if ($LASTEXITCODE) { throw '命令行发送未送达' }
            $result | Add-Member -NotePropertyName cli -NotePropertyValue $true
        } finally {
            Remove-Item -LiteralPath $fixture -ErrorAction SilentlyContinue
        }
    }
    $result | ConvertTo-Json -Compress
}

function Invoke-LabDeployment {
    $active = if (Test-Path $marker) { (Get-Content $marker -Raw).Trim() }
    if ($active -and $active -notin @('A','B')) { throw '开发版本记录损坏' }
    $next = if ($active -eq 'A') { 'B' } else { 'A' }
    $target = Join-Path $slots $next
    $current = if ($active) { Join-Path $slots $active }
    if ($Action -in @('live','arm')) {
        if (-not $current) { throw '请先部署以获得调试 CLI' }
        $cli = Join-Path $current 'deskbaton-cli.exe'
        $json = & $cli debug status
        if ($LASTEXITCODE -ne 0) { throw '真实实例未开启 --debug-control' }
        $live = $json | ConvertFrom-Json
        if ($live.lab) { throw '需要真实实例' }
        if ($Action -eq 'live') { $json; return }
        $peers = @($live.peers | Where-Object online)
        if ($peers.Count -ne 1 -or -not $peers[0].holding) { throw '需要唯一在线对端持棒' }
        & $cli debug return-when-holding -- $peers[0].name
        if ($LASTEXITCODE -ne 0) { throw '自动交回未就绪' }
        return
    }

    if ($Action -eq 'status') {
        $installed = @(Get-Process -Name deskbaton-gui -ErrorAction SilentlyContinue |
            Where-Object { $_.Path -and -not $_.Path.StartsWith($slots + '\', [StringComparison]::OrdinalIgnoreCase) } |
            Select-Object Id,SessionId,FileVersion)
        $state = if ($current -and (Get-LabProcess $current)) { Get-LabStatus $current }
        [ordered]@{slot=$active; lab=$state; other_panels=$installed} | ConvertTo-Json -Depth 7
        return
    }
    if ($Action -eq 'logs') {
        Get-Content (Join-Path $lab 'logs\deskbaton.log') -Tail 100 -Encoding UTF8
        return
    }
    if ($Action -eq 'stop-watch') {
        if ($current -and $WatchId -and (Get-LabProcess $current).Id -eq $WatchId) {
            Stop-LabPanel $current
        }
        return
    }
    if ($Action -in @('install','build','deploy','verify','verify-bin','watch')) {
        $stage = Expand-LabBundle
        try {
            $bin = $stage
            if ($Action -eq 'watch' -and $current -and (Get-LabProcess $current)) {
                throw '已有 Windows 测试面板在运行'
            }
            if ($Action -notin @('install','verify-bin','watch')) {
                Build-LabPanel $stage
                $bin = Join-Path $root 'target\debug'
                if ($Action -eq 'build') { return }
            }
            if (Get-LabProcess $target) { throw '目标版本仍在运行' }
            New-Item -ItemType Directory -Path $target -Force | Out-Null
            $ready = Join-Path $target 'ready.txt'
            if (Test-Path $ready) { Remove-Item -LiteralPath $ready }
            foreach ($name in $names) {
                $inputFile = Join-Path $bin $name
                $outputFile = Join-Path $target $name
                Copy-Item -LiteralPath $inputFile -Destination $outputFile -Force
                if ((Get-FileHash $inputFile).Hash -ne (Get-FileHash $outputFile).Hash) { throw "文件校验失败 $name" }
            }
            Set-Content -Path $ready -Value $Digest -Encoding ASCII
        } finally {
            Remove-Item -LiteralPath $stage -Recurse -Force
        }
    } elseif (-not $current) {
        throw '尚未部署测试实例'
    }

    switch ($Action) {
        'stop' { Stop-LabPanel $current; return }
        'test' { Test-LabPanel $current; return }
        'restart' { $target = $current; $next = $active }
        'rollback' { if (-not (Test-Path (Join-Path $target 'ready.txt'))) { throw '没有可回退的开发版本' } }
        'hide' { Get-LabStatus $current | Out-Null; Invoke-LabCommand $current @('hide') | ConvertTo-Json; return }
        { $_ -in @('show','screenshot') } {
            Get-LabStatus $current | Out-Null
            $shown = Invoke-LabCommand $current @('show',$Tab)
            if ($Action -eq 'show') { $shown | ConvertTo-Json; return }
            try {
                $null = Invoke-LabCommand $current @('screenshot')
                $image = Join-Path $lab 'panel.png'
                if ((Get-Item $image).Length -lt 100) { throw '截图为空' }
                Copy-Item -LiteralPath $image -Destination (Join-Path $root "$Tab.png") -Force
            } finally {
                Invoke-LabCommand $current @('hide') | Out-Null
            }
            return
        }
    }
    $running = $current -and (Get-LabProcess $current)
    if ($running) { Stop-LabPanel $current }
    try {
        $state = Start-LabPanel $target
        $verify = $Action -in @('verify','verify-bin')
        if ($verify) {
            $result = Test-LabPanel $target
            if (-not $running) { Stop-LabPanel $target }
        }
        Set-Content -Path $marker -Value $next -Encoding ASCII
        if ($Action -eq 'watch') {
            Invoke-LabCommand $target @('show','handoff') | Out-Null
            @{slot=$next;pid=$state.pid} | ConvertTo-Json -Compress
        } elseif ($verify) { $result } else { $state | ConvertTo-Json -Depth 5 }
    } catch {
        $failure = $_
        if ($current -ne $target) {
            Stop-LabPanel $target
            if ($running) { Start-LabPanel $current | Out-Null }
        }
        throw $failure
    }
}

$lock = [IO.File]::Open((Join-Path $root 'operation.lock'),'OpenOrCreate','ReadWrite','None')
try { Invoke-LabDeployment } finally { $lock.Dispose() }
