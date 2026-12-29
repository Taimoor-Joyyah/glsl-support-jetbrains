$ErrorActionPreference='Stop'
. "$PSScriptRoot/distribution.ps1"
& (Get-GlslPython) "$PSScriptRoot/check-distribution.py" (Get-GlslDistribution)
if($LASTEXITCODE){exit $LASTEXITCODE}
& (Get-GlslPython) "$PSScriptRoot/test-packaging.py" (Get-GlslDistribution)
exit $LASTEXITCODE
