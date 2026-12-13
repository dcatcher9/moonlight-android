param(
    [int]$WaitForA1Pid = 0,
    [string[]]$Arms = @('A1', 'A2a', 'A2b', 'A3a', 'A3b', 'A4', 'A5'),
    [string]$TrainPython = 'E:/ApolloDev/venvs/artistic-policy/Scripts/python.exe',
    [string]$ScorePython = 'E:/ApolloDev/modelopt-py312/Scripts/python.exe',
    [string]$Benchmark = 'E:/ApolloDev/sbs_bench/datasets/prepared/extended-v4',
    [string]$Dav2Source = 'E:/ApolloDev/third_party/Depth-Anything-V2'
)

$ErrorActionPreference = 'Stop'
Set-Location (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$root = 'build/zipdepth-xr/ablations'
New-Item -ItemType Directory -Path $root -Force | Out-Null
$source = 'build/zipdepth-repo'
$steps = 4000
$baseCheckpoint = Join-Path $source 'checkpoints/zipdepth_base.pth'
$index = 'build/zipdepth-xr/data/training-index-disjoint.json'
$runtime = (Resolve-Path 'build/zipdepth-xr/training-deps').Path
$env:PYTHONPATH = $runtime
$env:CC = Join-Path $runtime 'triton/runtime/tcc/tcc.exe'
$env:TORCHINDUCTOR_CACHE_DIR = (Join-Path (Resolve-Path 'build/zipdepth-xr').Path 'torch-compile')
$env:TORCHINDUCTOR_COMPILE_THREADS = '1'
$env:OPENBLAS_NUM_THREADS = '1'

function Read-ArmQuality([string]$Name) {
    $result = Get-Content -Raw -LiteralPath (Join-Path $root "$Name/ablation-score.json") | ConvertFrom-Json
    $metrics = $result.overall.$Name
    if ($metrics.frames -ne 192 -or $metrics.edge_f1_qualified_frames -ne 129) {
        throw "Missing comparable holdout evidence for $Name."
    }
    $gates = @(($metrics.polarity_pass_frames -eq 192), ($metrics.macro_clip_affine_nrmse_pct -le 16.5),
        ($metrics.macro_clip_edge_f1_qualified -ge 42), ($metrics.macro_clip_spearman_pct -ge 82),
        ($metrics.macro_clip_ordinal_accuracy_pct -ge 85.8))
    [pscustomobject]@{
        Name = $Name
        PassedGates = @($gates | Where-Object { $_ -eq $true }).Count
        Edge = $metrics.macro_clip_edge_f1_qualified
        Error = $metrics.macro_clip_affine_nrmse_pct
    }
}

function Select-Arm([string[]]$Names) {
    $scores = foreach ($name in $Names) { Read-ArmQuality $name }
    ($scores | Sort-Object -Property @{Expression='PassedGates';Descending=$true},
        @{Expression='Edge';Descending=$true}, Error, Name | Select-Object -First 1).Name
}

if ($WaitForA1Pid -gt 0) {
    $trainer = Get-CimInstance Win32_Process -Filter "ProcessId = $WaitForA1Pid"
    if ($trainer -and $trainer.CommandLine -notmatch 'ablations/A1\b') {
        throw 'The supplied PID does not identify the separate A1 control.'
    }
    if ($trainer) {
        Write-Output 'Waiting for the existing A1 control to finish.'
        Wait-Process -Id $WaitForA1Pid -ErrorAction SilentlyContinue
    }
    if (-not (Test-Path -LiteralPath (Join-Path $root 'A1/student-004000.pth'))) {
        throw 'A1 ended without the final checkpoint. The remaining arms have not started.'
    }
}

foreach ($arm in $Arms) {
    if ($arm -cnotin @('A1', 'A2a', 'A2b', 'A3a', 'A3b', 'A4', 'A5')) { throw "Unknown arm $arm" }
    $dir = Join-Path $root $arm
    $final = Join-Path $dir ('student-{0:D6}.pth' -f $steps)
    $score = Join-Path $dir 'ablation-score.json'
    $tier = if ($arm -eq 'A5') { 'xr_balanced' } else { 'xr_fast' }
    $extra = @()
    if ($arm -in @('A4', 'A5')) {
        $winner = Select-Arm @('A3a', 'A3b')
        $objective = if ($winner -eq 'A3a') { 'base-coarse' } else { 'large-coarse' }
        $extra += @('--winning-objective', $objective)
        if ($arm -eq 'A5') {
            $tailWinner = Select-Arm @($winner, 'A4')
            $neighbors = if ($tailWinner -eq 'A4') { '9' } else { '4' }
            $extra += @('--winning-neighbors', $neighbors)
        }
    }
    if (-not (Test-Path -LiteralPath $final)) {
        if (Test-Path -LiteralPath (Join-Path $dir 'latest.pt')) { $extra += '--resume' }
        $log = Join-Path $root "$arm-run-$(Get-Date -Format 'yyyyMMdd-HHmmss').log"
        Write-Output "Training $arm on 64,000 views. See $log."
        & $trainPython -u tools/train-zipdepth-xr.py --zipdepth-source $source --zipdepth-checkpoint $baseCheckpoint `
            --dav2-source $Dav2Source `
            --dav2-checkpoint build/zipdepth-xr/data/teachers/depth_anything_v2_vitl.pth --index $index `
            --silicon-report build/zipdepth-xr/zdxr-20261203-144051/results.json `
            --fixtures app/build/litert-ab-20261201/optimization/projection/tail --output $dir --tier $tier `
            --ablation $arm --steps $steps --batch-size 16 --teacher-batch-size 4 --workers 3 `
            --compile inductor --feature-alignment-steps 32 @extra *> $log
        if ($LASTEXITCODE -ne 0) { throw "$arm training failed. See $log." }
    }
    if (-not (Test-Path -LiteralPath $score)) {
        & $trainPython -u tools/predict-zipdepth-xr-ablation.py --run $dir --source $source --eval-root $benchmark `
            --device cuda *> (Join-Path $dir 'prediction.log')
        if ($LASTEXITCODE -ne 0) { throw "$arm prediction failed. See $dir/prediction.log." }
        & $scorePython -u tools/score-zipdepth-xr-ablation.py --run $dir --eval-root $benchmark --name $arm `
            *> (Join-Path $dir 'score.log')
        if ($LASTEXITCODE -ne 0) { throw "$arm scoring failed. See $dir/score.log." }
        Read-ArmQuality $arm | ConvertTo-Json -Compress
    }
}
