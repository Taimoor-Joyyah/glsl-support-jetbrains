param([Parameter(Mandatory)][string]$IdeHome,[switch]$DocsWindow,[switch]$Fresh,[switch]$Upgrade,[string]$ShaderProject,
    [Guid]$UpgradeId,[ValidateSet('previous','upgrade','restart')][string]$UpgradeStep,[switch]$InspectionUpgrade)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
. "$PSScriptRoot/distribution.ps1"
$sdk=(Resolve-Path -LiteralPath $IdeHome).Path
$info=Get-Content -LiteralPath "$sdk/product-info.json" -Raw | ConvertFrom-Json
$launch=$info.launch | Where-Object { $_.os -eq 'Windows' -and $_.arch -in @('amd64','x86_64') } | Select-Object -First 1
if(!$launch){$launch=$info.launch[0]}
$base=[IO.Path]::GetFullPath("build/ide-tests/$($info.productCode)-$($info.buildNumber)")
if($Upgrade -or ($InspectionUpgrade -and !$UpgradeStep)) {
    $id=[Guid]::NewGuid()
    foreach($step in 'previous','upgrade','restart'){
        & "$PSScriptRoot/ide-test.ps1" -IdeHome $sdk -UpgradeId $id -UpgradeStep $step -InspectionUpgrade:$InspectionUpgrade
        if($LASTEXITCODE){exit $LASTEXITCODE}
    }
    return
}
if($Fresh){$base=Join-Path $base ("clean-"+[Guid]::NewGuid().ToString('N'))}
if($UpgradeStep){$base=Join-Path $base ("upgrade-"+$UpgradeId.ToString('N'))}
$run=Join-Path $base ([Guid]::NewGuid().ToString('N'))
$project="$run/project"
if($UpgradeStep){$project="$base/Shader 项目"}
New-Item -Type Directory -Force $run | Out-Null
New-Item -Type Directory -Force "$project/.idea","$project/first","$project/second","$base/config","$base/system","$base/plugins","$base/log" | Out-Null
$zip=Get-GlslDistribution
if($UpgradeStep -eq 'previous'){
    $name=if($InspectionUpgrade){'GLSL-Support-OpenGL-Vulkan-1.4.0.zip'}else{'GLSL-Support-OpenGL-Vulkan-1.3.1-windows-x86_64.zip'}
    if($InspectionUpgrade){
        $profiles="$project/.idea/inspectionProfiles"
        New-Item -Type Directory -Force $profiles | Out-Null
        '<component name="InspectionProjectProfileManager"><profile version="1.0"><option name="myName" value="Project Default"/><inspection_tool class="GlslSupportAnalysis" enabled="false" level="WARNING" enabled_by_default="false"/></profile></component>' | Set-Content -LiteralPath "$profiles/Project_Default.xml" -Encoding utf8NoBOM
        '<component name="InspectionProjectProfileManager"><settings><option name="USE_PROJECT_PROFILE" value="true"/><version value="1.0"/></settings></component>' | Set-Content -LiteralPath "$profiles/profiles_settings.xml" -Encoding utf8NoBOM
    }
    $zip=(Resolve-Path -LiteralPath "dist/$name").Path
    if((Get-Content dist/SHA256SUMS) -notcontains "$((Get-FileHash $zip).Hash)  $name"){throw 'Previous ZIP checksum mismatch'}
} elseif($UpgradeStep -eq 'upgrade'){
    Move-Item -LiteralPath "$base/plugins/GLSLSupport" -Destination "$base/previous"
}
if($UpgradeStep -ne 'restart'){[IO.Compression.ZipFile]::ExtractToDirectory($zip,"$base/plugins",$true)}
Copy-Item -LiteralPath 'build/test-plugin/GLSLSupportTests' -Destination "$base/plugins" -Recurse -Force
'<project version="4"><component name="ProjectModuleManager"><modules><module fileurl="file://$PROJECT_DIR$/shader.iml" filepath="$PROJECT_DIR$/shader.iml"/></modules></component></project>' | Set-Content -Encoding utf8NoBOM "$project/.idea/modules.xml"
'<module type="EMPTY_MODULE" version="4"><component name="NewModuleRootManager"><content url="file://$MODULE_DIR$"/><orderEntry type="sourceFolder" forTests="false"/></component></module>' | Set-Content -Encoding utf8NoBOM "$project/shader.iml"
'<project version="4"><component name="GlslAnalyzerSettings"><option name="shaderStageMacros" value="TESS_EVALUATION=OLD_TESS"/><option name="includeSearchPaths" value="legacy-headers"/></component></project>' | Set-Content -Encoding utf8NoBOM "$project/.idea/glslAnalyzer.xml"
'<project version="4"><component name="GlslVariantSettings"><option name="files"><list><FileState><option name="url" value="file://$PROJECT_DIR$/legacy.glsl"/><option name="defaultVariantId" value="imported"/><option name="variants"><list><VariantState><option name="id" value="imported"/><option name="name" value="Imported"/><option name="definitions"><list><MacroState><option name="name" value="ZED"/><option name="value" value="2"/></MacroState><MacroState><option name="name" value="ALPHA"/><option name="value" value="1"/></MacroState></list></option></VariantState></list></option></FileState></list></option></component></project>' | Set-Content -Encoding utf8NoBOM "$project/.idea/glslVariants.xml"
'const float value = 1.0;' | Set-Content -Encoding utf8NoBOM "$project/common.glslh"
Copy-Item -LiteralPath 'test-data/editor/glslSupport.xml' -Destination "$project/settings-example.xml"
@'
#version 450
layout(location=0) out vec2 uv;
void main(){
    vec4 currentClip = vec4(1);
    uv = currentClip.xyl / currentClip.w;
    gl_Position = currentClip;
}
'@ | Set-Content -Encoding utf8NoBOM "$project/swizzle.vert"
'#ifndef ROOT_SHADER
#error Compile through the owning shader
#endif
float readValue(vec2 v){return v.z;}' | Set-Content -Encoding utf8NoBOM "$project/swizzle.glslh"
'#version 450
#define ROOT_SHADER 1
#include "swizzle.glslh"
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/header-owner.frag"
'glad_glDrawArrays(GL_TRIANGLES, 0, 3);' | Set-Content -Encoding utf8NoBOM "$project/calls.cpp"
'GL.glBindTexture(target, texture)' | Set-Content -Encoding utf8NoBOM "$project/calls.py"
'void main(){float x=1.;}' | Set-Content -Encoding utf8NoBOM "$project/format.frag"
'#version 450
float shade(
float x,
float y
) {
return max(
x,
y
);
}' | Set-Content -Encoding utf8NoBOM "$project/continuation.frag"
foreach($name in 'cleanup-one','cleanup-two'){
    '#version 460 core
#define QUALITY 1
#define QUALITY 1
#define QUALITY 1
#define KEEP 2
#define KEEP 2 // preserve this comment
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/$name.frag"
}
'#version 460 core
#include "../outside.glslh"
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/repair-unsafe.frag"
'#version 460 core
#include "fresh/guarded.glslh"
#include "collision.glslh"
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/repair-create.frag"
'float adjustTerm(float value){ return value+0.125; }' | Set-Content -Encoding utf8NoBOM "$project/repair-nested.glslh"
'#ifdef USE_NESTED
#include "repair-nested.glslh"
#endif
float repairWeight(float value){ return value*0.5; }' | Set-Content -Encoding utf8NoBOM "$project/repair.glslh"
'#version 460 core
#define USE_NESTED 1
void main(){float value=repairWeight(1.0);}' | Set-Content -Encoding utf8NoBOM "$project/repair-helper.frag"
'#version 460 core
#include "repiar.glslh"
void main(){float value=repairWeight(1.0);}' | Set-Content -Encoding utf8NoBOM "$project/repair-path.frag"
'#version 460 core
void main(){vec2 v=vec2(0.); v=v.xg;}' | Set-Content -Encoding utf8NoBOM "$project/repair-selector.frag"
'#version 460 core
#include "pick-local.glslh"
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/repair-quoted.frag"
'#version 460 core
#include <pick-root.glslh>
#include "pick-local.glslh"
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/repair-destination.frag"
'#version 460 core
void main(){vec2 v=vec2(0.); v.xx=v;}' | Set-Content -Encoding utf8NoBOM "$project/repair-write.frag"
'#version 460 core
#define TIME_STEP 8
#define TIME_STEP 16
void main(){}' | Set-Content -Encoding utf8NoBOM "$project/repair-conflict.frag"
'#version 460 core
void main(){
    float x=3/2;
    bool b=false;
    x=smoothstep(1.,0.,x);
    if(b=true){x=clamp(x,1.,0.);}
    vec3 v=vec3(x);
    normalize(v);
}' | Set-Content -Encoding utf8NoBOM "$project/repair-options.frag"
'#version 460 core
void main();' | Set-Content -Encoding utf8NoBOM "$project/repair-main.frag"
@'
#version 450
#ifdef BROKEN
#error intentional test variant
#endif
struct Light { vec3 color; };
layout(std140,binding=0) uniform Scene { float amount; vec3 tint; } scene;
layout(location=0) out vec3 col;
void main() {
    col = normalize(scene.tint) + vec3(0.1,0.2,0.3);
    gl_Position = vec4(col,1.0);
}
'@ | Set-Content -Encoding utf8NoBOM "$project/tools.vert"
@'
#version 450
layout(location=0) in vec3 col;
layout(location=0) out vec4 pixel;
void main(){pixel=vec4(col,1);}
'@ | Set-Content -Encoding utf8NoBOM "$project/tools.frag"
"#version 450`n#include `"common.glslh`"`nvoid main(){gl_Position=vec4(value);}" | Set-Content -Encoding utf8NoBOM "$project/scene.vert"
$jvm=@($launch.additionalJvmArguments | ForEach-Object { $_.Replace('%IDE_HOME%',$sdk).Replace('$IDE_HOME',$sdk) })
$classpath=($launch.bootClassPathJarNames | ForEach-Object {Join-Path "$sdk/lib" $_}) -join ';'
$result="$run/result.txt"
$ideaLog=Join-Path $base 'log/idea.log'
$priorLength=if(Test-Path -LiteralPath $ideaLog){(Get-Item -LiteralPath $ideaLog).Length}else{0}
# Desktop IDEs process external-project file changes in the background. Use the same dispatch
# in the headless fixture so PyCharm does not collect project settings inside a VFS write action.
$asyncImport='-Dexternal.system.auto.import.headless.async=true'
$headless="-Djava.awt.headless=$((!$DocsWindow).ToString().ToLowerInvariant())"
$docs="-Dglsl.test.docsWindow=$(([bool]$DocsWindow).ToString().ToLowerInvariant())"
$fixtures=[IO.Path]::GetFullPath('test-data/reference/upstream')
$testOptions=@($headless,$docs,$asyncImport,"-Dglsl.test.khronos=$fixtures",'-Didea.trust.all.projects=true','-Didea.auto.reload.plugins=false',
    '-Didea.required.plugins.id=com.glslsupport.tests',"-Dglsl.test.result=$result")
$jvm+=$testOptions
if($ShaderProject){
    # Always run this optional regression on a disposable copy, including the original pipeline settings.
    $shaders=Join-Path $ShaderProject 'Engine/resources/shaders'
    $fixtures=Join-Path $ShaderProject 'Tests/Engine/Rendering/Fixtures'
    foreach($source in Get-ChildItem -LiteralPath $shaders,$fixtures -Recurse -File){
        if($source.Extension -notin '.glsl','.glslh','.frag','.vert','.geom','.tesc','.tese','.comp'){continue}
        $copy=Join-Path $project ([IO.Path]::GetRelativePath($ShaderProject,$source.FullName))
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($copy)) | Out-Null
        [IO.File]::Copy($source.FullName,$copy)
    }
    Copy-Item -LiteralPath (Join-Path $ShaderProject '.idea/glslSupport.xml') -Destination "$project/.idea/glslSupport.xml"
    $jvm+='-Dglsl.test.shaderProject=true'
}
if($UpgradeStep){$jvm+="-Dglsl.test.upgrade=$UpgradeStep"}
if($InspectionUpgrade){$jvm+='-Dglsl.test.inspectionUpgrade=true'}
$jvm+=@('-Xmx1300m',
    "-Didea.home.path=$sdk","-Didea.config.path=$base/config","-Didea.system.path=$base/system","-Didea.plugins.path=$base/plugins","-Didea.log.path=$base/log",
    '--enable-native-access=ALL-UNNAMED','-cp',$classpath,$launch.mainClass,'glsl-support-test')
if($info.productCode -eq 'CL'){
    . "$PSScriptRoot/clion-launch.ps1"
    $start=New-GlslClionLauncher $sdk $base (Join-Path $run 'test.vmoptions') $testOptions
    $start.ArgumentList.Add('glsl-support-test')
}else{
    $start=[Diagnostics.ProcessStartInfo]::new((Join-Path $sdk $launch.javaExecutablePath))
    foreach($arg in $jvm){$start.ArgumentList.Add($arg)}
}
# Some IDEs ship a boot classpath longer than the Windows process command line.
$argsFile=Join-Path $run 'java.args'
$start.ArgumentList | ForEach-Object {'"'+$_.Replace('\','\\').Replace('"','\"')+'"'} | Set-Content -LiteralPath $argsFile -Encoding utf8NoBOM
$start.ArgumentList.Clear()
$start.ArgumentList.Add("@$argsFile")
# The Windows JVM decodes @files in the system code page. Pass Unicode paths through the environment.
$start.Environment['GLSL_TEST_PROJECT']=$project
$start.UseShellExecute=$false
$start.CreateNoWindow=$true
$start.WindowStyle='Hidden'
$start.RedirectStandardOutput=$true
$start.RedirectStandardError=$true
$proc=[Diagnostics.Process]::Start($start)
$stdout=$proc.StandardOutput.ReadToEndAsync()
$stderr=$proc.StandardError.ReadToEndAsync()
$timeout=if($DocsWindow){360000}else{240000}
if(!$proc.WaitForExit($timeout)){
    $proc.Kill($true)
    [IO.File]::WriteAllText("$run/console.log",$stdout.Result+$stderr.Result)
    throw "IDE test exceeded $($timeout/60000) minutes. See $base/log and $run/console.log"
}
[IO.File]::WriteAllText("$run/console.log",$stdout.Result+$stderr.Result)
$code=$proc.ExitCode
if(Test-Path -LiteralPath $result){Get-Content -LiteralPath $result}
else{Get-Content -LiteralPath "$run/console.log" -Tail 35;throw "IDE test did not produce a result. See $run"}
if($code){exit $code}
if((Get-Content -Raw -LiteralPath $result) -notmatch '^PASS'){exit 1}
if(Test-Path -LiteralPath $ideaLog){
    $stream=[IO.File]::Open($ideaLog,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
    try{
        if($stream.Length -ge $priorLength){$null=$stream.Seek($priorLength,[IO.SeekOrigin]::Begin)}
        $reader=[IO.StreamReader]::new($stream)
        $log=$reader.ReadToEnd()
        $display=[regex]::Escape((Get-GlslDescriptor).'idea-plugin'.name)
        if($log -match "(?m)^.*(?:SEVERE|ERROR) - .*?(Non-StubBasedPsiElement.*GLSL|Unknown bundled file template: GLSL|Plugin to blame: (?:$display|GLSL Support IDE tests) version:).*$"){
            $finding=$Matches[0]
            Add-Content -LiteralPath $result -Value "FAIL $finding"
            throw "The IDE logged a GLSL plugin error: $finding"
        }
    }finally{$stream.Dispose()}
}
