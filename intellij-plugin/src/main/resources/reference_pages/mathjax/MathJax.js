// The pinned Khronos pages point here. Keep all lazy loads beside this file, even on file: URLs.
(() => {
    const base = new URL(".", document.currentScript.src).href.slice(0, -1);
    // Some pages mix <math> and <mml:math>, with the namespace declared only on individual equations.
    // MathJax discovers prefixes on the root document element.
    document.documentElement.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:mml",
        "http://www.w3.org/1998/Math/MathML");
    window.MathJax = {
        // Load only the renderer components. The full accessibility bundle starts a web worker.
        loader: {paths: {mathjax: base, fonts: base}, load: ["input/tex", "input/mml", "output/svg"]},
        output: {fontPath: base + "/mathjax-newcm-font"},
        tex: {inlineMath: [["$", "$"], ["\\(", "\\)"]]},
        // Some OpenGL constants contain TeX subscripts inside <code>.
        options: {skipHtmlTags: {"[-]": ["code"]}}
    };
    const renderer = document.createElementNS("http://www.w3.org/1999/xhtml", "script");
    renderer.src = base + "/startup.js";
    document.head.appendChild(renderer);
})();
