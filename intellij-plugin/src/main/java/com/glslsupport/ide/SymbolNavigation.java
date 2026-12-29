package com.glslsupport.ide;
import com.glslsupport.lang.*;
import com.intellij.codeInsight.navigation.actions.TypeDeclarationProvider;
import com.intellij.ide.hierarchy.*;
import com.intellij.ide.util.treeView.NodeDescriptor;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.project.Project;
import com.intellij.psi.*;
import com.intellij.psi.search.*;
import com.intellij.psi.search.searches.*;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.util.*;
import java.util.*;
import javax.swing.JTree;
import org.jetbrains.annotations.*;

public final class SymbolNavigation {
    static GlslLanguage.Named named(PsiElement element) {
        if (element instanceof GlslLanguage.Named n)
            return n;
        if (element == null)
            return null;
        if (element.getParent() instanceof GlslLanguage.Named n)
            return n;
        var ref = element.getReference();
        if (ref == null && element.getParent() != null)
            ref = element.getParent().getReference();
        return ref != null && ref.resolve() instanceof GlslLanguage.Named n ? n : null;
    }
    static Syntax.Symbol symbol(PsiElement e) {
        return e == null ? null : ProjectAccess.model(e.getContainingFile()).declaration(e.getTextOffset());
    }
    private static Workspace.Location source(PsiElement e, Workspace graph) {
        String key = ProjectAccess.key(e.getContainingFile());
        if (!graph.active(key, e.getTextOffset()))
            return null;
        var hits = graph.resolve(key, e.getTextOffset());
        if (hits.isEmpty() || hits.stream().anyMatch(hit -> !graph.equivalent(hits.getFirst(), hit)))
            return null;
        return hits.getFirst();
    }
    static GlslLanguage.Named caller(PsiElement element) {
        if (element == null || !(element.getContainingFile() instanceof GlslLanguage.File file))
            return null;
        var model = ProjectAccess.model(file);
        for (var s : model.symbols)
            if (s.kind() == Syntax.Kind.FUNCTION && s.start() <= element.getTextOffset()
                && element.getTextOffset() < s.end())
                return ProjectAccess.named(file, new Workspace.Location(ProjectAccess.key(file), s));
        return null;
    }
    public static final class Types implements TypeDeclarationProvider {
        public PsiElement[] getSymbolTypeDeclarations(@NotNull PsiElement e) {
            if (!(e.getContainingFile() instanceof GlslLanguage.File file))
                return null;
            // A header's own pin can differ from that of the shader that made the request.
            var w = ProjectAccess.graph(file);
            var origin = source(e, w);
            if (origin == null) return null;
            var hits = new ArrayList<PsiElement>();
            for (String path : w.visible(ProjectAccess.key(file)))
                for (var type : w.files.get(path).named(origin.symbol().type()))
                    if ((type.kind() == Syntax.Kind.TYPE || type.kind() == Syntax.Kind.BLOCK)
                        && w.active(path, type.at())) {
                        var n = ProjectAccess.named(file, new Workspace.Location(path, type));
                        if (n != null)
                            hits.add(n);
                    }
            return hits.isEmpty() ? null : hits.toArray(PsiElement.EMPTY_ARRAY);
        }
    }
    public static final class Implementations
        implements QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
        public boolean execute(@NotNull DefinitionsScopedSearch.SearchParameters params,
            @NotNull Processor<? super PsiElement> consumer) {
            var e = params.getElement();
            if (!(e.getContainingFile() instanceof GlslLanguage.File file))
                return true;
            var context = PipelineContexts.of(file.getProject()).current(file);
            var graph = context.graph();
            var origin = source(e, graph);
            if (origin == null || origin.symbol().kind() != Syntax.Kind.FUNCTION) return true;
            var s = origin.symbol();
            var visible = graph.visible(ProjectAccess.key(file));
            for (var item : StubIndex.getElements(GlslLanguage.SymbolIndex.KEY, s.name(), file.getProject(),
                     GlobalSearchScope.projectScope(file.getProject()), GlslLanguage.Named.class)) {
                if (!PsiSearchScopeUtil.isInScope(params.getScope(), item)) continue;
                var f = item.getContainingFile();
                var model = ProjectAccess.model(f);
                var def = symbol(item);
                if (def == null || def.kind() != Syntax.Kind.FUNCTION || !def.parameters().equals(s.parameters())
                    || !model.word(model.indexAt(def.end() - 1)).equals("}"))
                    continue;
                String key = ProjectAccess.key(f);
                if (visible.contains(key)) {
                    if (!graph.active(key, def.at())) continue;
                } else {
                    // A standalone prototype may be implemented by shaders that include its header.
                    if (context.pipeline() != null || !file.getName().endsWith(".glslh")
                        || !Settings.of(file.getProject()).getState().includesEnabled) continue;
                    var owner = ProjectAccess.graph(f);
                    if (!owner.visible(key).contains(origin.file()) || !owner.active(origin.file(), s.at())
                        || !owner.active(key, def.at())) continue;
                }
                if (!consumer.process(item)) return false;
            }
            return true;
        }
    }
    public static final class Hierarchy implements HierarchyProvider {
        public PsiElement getTarget(@NotNull DataContext ctx) {
            var file = CommonDataKeys.PSI_FILE.getData(ctx);
            if (!(file instanceof GlslLanguage.File))
                return null;
            var editor = CommonDataKeys.EDITOR.getData(ctx);
            var e = CommonDataKeys.PSI_ELEMENT.getData(ctx);
            if (e == null && editor != null)
                e = file.findElementAt(editor.getCaretModel().getOffset());
            var n = named(e);
            return n != null && symbol(n) != null && symbol(n).kind() == Syntax.Kind.FUNCTION ? n : caller(e);
        }
        public @NotNull HierarchyBrowser createHierarchyBrowser(@NotNull PsiElement target) {
            return new Browser(target);
        }
        public void browserActivated(@NotNull HierarchyBrowser b) {
            ((Browser) b).changeView(CallHierarchyBrowserBase.getCallerType());
        }
    }
    static final class Browser extends CallHierarchyBrowserBase {
        Browser(PsiElement e) {
            super(e.getProject(), e);
        }
        protected void createTrees(@NotNull Map<? super String, ? super JTree> trees) {
            trees.put(getCallerType(), createTree(false));
            trees.put(getCalleeType(), createTree(false));
        }
        protected PsiElement getElementFromDescriptor(@NotNull HierarchyNodeDescriptor d) {
            return d.getPsiElement();
        }
        protected boolean isApplicableElement(@NotNull PsiElement e) {
            var s = symbol(e);
            return s != null && s.kind() == Syntax.Kind.FUNCTION;
        }
        protected Comparator<NodeDescriptor<?>> getComparator() {
            return Comparator.comparing(Object::toString);
        }
        protected HierarchyTreeStructure createHierarchyTreeStructure(
            @NotNull String mode, @NotNull PsiElement e) {
            return new HierarchyTreeStructure(e.getProject(), new Node(null, e, true)) {
                protected Object @NotNull[] buildChildren(@NotNull HierarchyNodeDescriptor d) {
                    var root = d.getPsiElement();
                    var s = symbol(root);
                    if (s == null)
                        return HierarchyNodeDescriptor.EMPTY_ARRAY;
                    var nodes = new LinkedHashSet<PsiElement>();
                    var f = root.getContainingFile();
                    if (mode.equals(getCallerType())) {
                        for (var ref : ReferencesSearch.search(root).findAll()) {
                            var call = caller(ref.getElement());
                            if (call != null)
                                nodes.add(call);
                        }
                    } else {
                        var m = ProjectAccess.model(f);
                        var w = ProjectAccess.graph(f);
                        String k = ProjectAccess.key(f);
                        for (var t : m.code) {
                            if (t.start() <= s.at() || t.start() >= s.end() || !w.active(k, t.start()))
                                continue;
                            int i = m.indexAt(t.start());
                            if (!m.word(i + 1).equals("("))
                                continue;
                            for (var loc : w.resolve(k, t.start()))
                                if (loc.symbol().kind() == Syntax.Kind.FUNCTION) {
                                    var n = ProjectAccess.named(f, loc);
                                    if (n != null)
                                        nodes.add(n);
                                }
                        }
                    }
                    return nodes.stream().map(x -> new Node(d, x, false)).toArray();
                }
            };
        }
    }
    static final class Node extends HierarchyNodeDescriptor {
        Node(NodeDescriptor parent, PsiElement e, boolean base) {
            super(e.getProject(), parent, e, base);
        }
        public boolean update() {
            super.update();
            var e = getPsiElement();
            if (e == null)
                return false;
            var s = symbol(e);
            myHighlightedText = new com.intellij.openapi.roots.ui.util.CompositeAppearance();
            myHighlightedText.getEnding().addText(s == null ? e.getText() : s.display());
            myName = myHighlightedText.getText();
            return true;
        }
    }
}
