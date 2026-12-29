param([string]$PreviousVersion='1.3.1',[string]$PreviousRevision='0beba9356beb042f122847157fcab14120094af2')
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
. "$PSScriptRoot/distribution.ps1"
$version=(Get-GlslDescriptor).'idea-plugin'.version
$report=[IO.Path]::GetFullPath("build/reports/$version")
$run=Join-Path $report ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force $run | Out-Null
$suffix=if([version]$PreviousVersion -lt [version]'1.4.0'){'-windows-x86_64'}else{''}
$old="GLSL-Support-OpenGL-Vulkan-$PreviousVersion$suffix.zip"
$previous=(Resolve-Path -LiteralPath "dist/$old").Path
if((Get-Content dist/SHA256SUMS) -notcontains "$((Get-FileHash $previous).Hash)  $old"){throw 'Previous ZIP checksum mismatch'}
$zips=[ordered]@{baseline=$previous;candidate=(Get-GlslDistribution)}
foreach($name in $zips.Keys){
    $path=Join-Path $run $name
    [IO.Compression.ZipFile]::ExtractToDirectory($zips[$name],$path)
    $source='benchmarks/ShaderBenchmark.java'
    if($name -eq 'baseline'){
        $source=Join-Path $path 'ShaderBenchmark.java'
        git show "${PreviousRevision}:benchmarks/ShaderBenchmark.java" | Set-Content -Encoding utf8NoBOM -LiteralPath $source
        if($LASTEXITCODE){throw 'Previous benchmark source unavailable'}
    }
    & javac --release 21 -cp "$path/GLSLSupport/lib/glsl-support.jar" -d $path $source
    if($LASTEXITCODE){throw "Unable to compile benchmark for $name"}
}

# Alternate order to reduce bias from warm filesystem caches and changing CPU frequency.
$samples=foreach($i in 1..5) {
    $order=@($zips.Keys)
    if($i % 2 -eq 0){[array]::Reverse($order)}
    foreach($name in $order){
        $path=Join-Path $run $name
        $lib="$path/GLSLSupport/lib"
        $jvm=[Diagnostics.ProcessStartInfo]::new((Get-Command java -CommandType Application | Select-Object -First 1).Source)
        $jvm.UseShellExecute=$false
        $jvm.RedirectStandardOutput=$true
        foreach($arg in @('-Xmx512m','--enable-native-access=ALL-UNNAMED','-cp',"$path;$lib/glsl-support.jar",
                'ShaderBenchmark',"$lib/native/win-x64/glsl_support.dll")){$jvm.ArgumentList.Add($arg)}
        $child=[Diagnostics.Process]::Start($jvm)
        $output=$child.StandardOutput.ReadToEndAsync()
        $peak=0L
        do {
            try{$child.Refresh();$peak=[Math]::Max($peak,$child.PeakWorkingSet64)}catch [InvalidOperationException]{}
        } until ($child.WaitForExit(20))
        if($child.ExitCode){throw "Benchmark failed for $name run $i"}
        $sample=$output.Result | ConvertFrom-Json -AsHashtable
        $sample.javaProcessPeakWorkingSetBytes=$peak
        $sample.build=$name
        $sample.run=$i
        $sample
        $child.Dispose()
    }
}
$medians=foreach($key in 'sourceIndexMs','warmCompletionP95Us','warmInspectionMedianMs','singleHeaderSweepMs','javaProcessPeakWorkingSetBytes'){
    $before=($samples | Where-Object build -eq 'baseline' | ForEach-Object {$_[$key]} | Sort-Object)[2]
    $after=($samples | Where-Object build -eq 'candidate' | ForEach-Object {$_[$key]} | Sort-Object)[2]
    [pscustomobject]@{metric=$key;baseline=$before;candidate=$after;changePercent=[math]::Round(100*($after/$before-1),1)}
}
[ordered]@{previous=$PreviousVersion;version=$version;previousSha256=(Get-FileHash $previous).Hash
    sha256=(Get-FileHash $zips.candidate).Hash;medians=$medians;samples=$samples} |
    ConvertTo-Json -Depth 5 | Set-Content -Encoding utf8NoBOM "$report/comparison.json"
$medians | Format-Table
