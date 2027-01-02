package com.glslsupport.bridge;

import static com.glslsupport.bridge.NativeCompiler.*;
import static org.junit.jupiter.api.Assertions.*;

import com.glslsupport.lang.*;
import com.glslsupport.lang.Formatting.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FormattingContextTest {
    @BeforeAll
    static void load() {
        NativeCompiler.load(Path.of(System.getProperty("glsl.native")));
    }

    @ParameterizedTest
    @EnumSource(Brace.class)
    void reformatAndLinkWrappedShader(Brace braces) {
        String text = """
            #version 450
            #define ABS(x) \\
                abs(x)
            layout(location=0) out vec4 color;
            struct Light {vec2 size;float softness;};
            float reflection(
            vec3 r,
            Light lamp
            ){
            vec2 uv=r.xy/r.z;
            vec2 mask=1.0-smoothstep(
            lamp.size-lamp.softness,
            lamp.size+lamp.softness,
            ABS(uv)
            );
            return mask.x*mask.y;
            }
            void main(){
            float x=reflection(vec3(1.),
            Light(vec2(0.5),0.1));
            for(int i=0;i<2;++i){if(x>0.){x-=0.1;}else{x+=0.2;}}
            do{x+=0.1;}while(x<0.);
            switch(int(x)){case 0:x=1.;break;default:x*=0.5;}
            color=vec4(x>0.?x:0.);
            }
            """;
        for (boolean compact : List.of(true, false)) {
            var style = new Style(new Indent(4, 4, compact, 4, true, true, true),
                new Blocks(braces, braces, braces, !compact, !compact, 1, 1),
                compact ? EnumSet.noneOf(Space.class) : EnumSet.allOf(Space.class), Set.of("if", "while"));
            String output = Formatting.format(text, 0, text.length(), style).apply(text);
            assertEquals(output, Formatting.format(output, 0, output.length(), style).apply(output));
            for (int target : List.of(0, 11)) {
                var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, target, 0, "", Map.of());
                var unit = new Unit("format.frag", output, cfg);
                var result = NativeCompiler.compile(new Request(target, Operation.LINK, List.of(unit), Map.of(), List.of()));
                assertTrue(result.success(), output + "\n" + result.log());
            }
        }
    }
}
