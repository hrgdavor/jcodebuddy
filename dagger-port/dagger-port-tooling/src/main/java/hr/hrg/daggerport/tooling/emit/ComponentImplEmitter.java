package hr.hrg.daggerport.tooling.emit;

import hr.hrg.daggerport.tooling.model.Binding;
import hr.hrg.daggerport.tooling.model.BindingKey;
import hr.hrg.daggerport.tooling.model.ComponentGraph;
import hr.hrg.daggerport.tooling.model.Multibinding;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.AccessorSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BindsSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderMethodSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ComponentSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Emits the {@code Dagger<X>} component implementation — the last half of step 4, in the shape the
 * Dagger 2.55 oracle writes it (studied from {@code DaggerMainAppComponent} and
 * {@code DaggerOrgComponent}):
 *
 * <ul>
 *   <li>a {@code public final class Dagger<X>} with a private constructor and the builder shape:
 *       {@code builder()} plus — only when the component declares no {@code @Component.Builder} —
 *       {@code create()} and a {@code public static final class Builder} with one setter per
 *       concrete wired module that lazily instantiates it in {@code build()} (the always-present
 *       default builder, {@code DaggerMainAppComponent} L619-631). A component with
 *       {@code @Component.Builder} gets only {@code builder()} and a {@code private static final
 *       class Builder implements X.Builder} whose setters null-check their argument and whose
 *       {@code build()} runs {@code Preconditions.checkBuilderRequirement} per {@code @BindsInstance}
 *       value and passes freshly constructed concrete modules ({@code DaggerOrgComponent}
 *       L421-448; an abstract {@code @Binds} module is never instantiated).</li>
 *   <li>a {@code private static final class XImpl implements X} holding one {@code Provider<T>}
 *       field per reached binding (named after the binding, {@link EmitterSupport.NameAllocator}-
 *       deduplicated), assigned in dependency-first order in {@code initialize}/{@code initialize2}/
 *       … chunks of 25: {@code DoubleCheck.provider(...)} for scoped bindings, the bare factory for
 *       unscoped ones, {@code InstanceFactory.create(param)} for {@code @BindsInstance} values, and
 *       {@code InstanceFactory.create((X) xImpl)} for component self-injection (oracle fact F4). An
 *       {@code @BindsInstance} value an accessor reads itself also gets a plain field (the
 *       oracle's {@code mainApp}).</li>
 *   <li>multibinding aggregation: the accessor getter returns {@code ImmutableSet.<T>of(contrib())}
 *       for an {@code @IntoSet} contribution and {@code ImmutableSet.<T>copyOf(contrib())} for an
 *       {@code @ElementsIntoSet} one; the private contribution method calls the factory's static
 *       helper with resolved values — or, for an unscoped constructor-injected dependency of the
 *       contribution, a private method that constructs it inline (the oracle's {@code rpcReloadIvr()}).
 *       An inline-rendered dependency is never requested by the multibinding root walk; when the
 *       set is consumed its provider field materialises with the contribution block — the oracle
 *       declares {@code rpcReloadIvrProvider} directly before {@code rpcContribProvider} (L1223),
 *       not at the root's parameter position.
 *       A set that another binding consumes as a {@code Set} parameter additionally gets a
 *       {@code setOf...Provider} field built with {@code SetFactory.<T>builder(individuals, collections).add…Provider(…).build()}
 *       — the two builder sizes pre-size the provider lists; an {@code @IntoSet} contribution adds
 *       an individual provider, an {@code @ElementsIntoSet} one a collection provider. An instance
 *       contribution read this way makes its module an impl field (the oracle's {@code mainModule}).</li>
 *   <li>cycles: the emission mirrors Dagger 2.55's {@code FrameworkFieldInitializer} state
 *       machine exactly. Each binding field is UNINITIALIZED until first referenced; the first
 *       reference marks it INITIALIZING and builds its creation expression, which initializes the
 *       dependencies first (post-order: dependencies' declarations and assignments are emitted
 *       before the node's own). A reference to a field while it is still INITIALIZING is a back
 *       edge onto the node itself: the field is declared and assigned {@code new DelegateFactory<>()}
 *       at that point and the node turns DELEGATED; when the node's subtree unwinds, its real
 *       provider is installed with {@code DelegateFactory.setDelegate(...)} — inline in the
 *       emission stream, right after the node's last dependency (the oracle's
 *       {@code DaggerMainAppComponent} L1410-1411: {@code setDelegate(provideRpcEntityChange)}
 *       directly after {@code rpcEntityChangeImpl}; L1456-1458 likewise). Only the back-edge
 *       target is deferred — consumers of a delegated field are wired immediately against the
 *       placeholder ({@code rpcReload} L1331 right after the {@code organizationManager}
 *       placeholder L1330). No {@code get()} runs during initialization, so a placeholder
 *       reference captured by a later factory call is safe. A multibinding is initialized on its
 *       first reference like any node (its contribution dependencies first, then the contribution
 *       field, then the set field — the oracle assigns the handlers L1384-1399 before
 *       {@code handlerContribProvider} L1400); a back edge onto a multibinding itself has no
 *       oracle shape in this tree and is refused ({@code multibinding_cycle}).</li>
 * </ul>
 *
 * <p>Field declaration order follows the same recursion: a normal field is declared after all of
 * its dependencies' declarations (Dagger registers {@code getOrCreateField} after building the
 * creation expression), a delegated field at its placeholder moment — so the oracle declares
 * {@code organizationManagerProvider} (L711) directly before its consumer {@code rpcReloadProvider}
 * (L712). The initialize chunks partition the emission stream into 25-statement methods
 * ({@code STATEMENTS_PER_METHOD}), {@code setDelegate} lines included.</p>
 */
public final class ComponentImplEmitter {

    /** The oracle splits the initialization sequence into methods of at most 25 assignments. */
    private static final int CHUNK_SIZE = 25;

    /** Generated signatures wrap past 100 columns (member indent included), 4-space continuation. */
    private static final int WRAP_WIDTH = 100;

    private static final int MEMBER_INDENT = 4;

    private static final String WRAP_CONTINUATION = "    ";

    private static final String INSTANCE_FACTORY = "dagger.internal.InstanceFactory";
    private static final String SET_FACTORY = "dagger.internal.SetFactory";
    private static final String DELEGATE_FACTORY = "dagger.internal.DelegateFactory";
    private static final String IMMUTABLE_SET = "com.google.common.collect.ImmutableSet";

    private ComponentImplEmitter() {
    }

    /** Renders the {@code Dagger<X>} file for one assembled component graph. */
    public static EmittedFile componentImpl(ComponentGraph graph) {
        Plan plan = new Plan(graph);
        return plan.render();
    }

    // ------------------------------------------------------------------ nodes

    private sealed interface Node permits
            ProvidesNode, BindsNode, InstanceNode, ConstructorNode, SelfNode, MultibindingNode {
        BindingKey key();
    }

    private record ProvidesNode(BindingKey key, String fieldName, Binding.Provides binding)
            implements Node {
    }

    private record BindsNode(BindingKey key, String fieldName, Binding.Binds binding)
            implements Node {
    }

    private record InstanceNode(BindingKey key, String fieldName, Binding.Instance binding)
            implements Node {
    }

    private record ConstructorNode(BindingKey key, String fieldName, InjectSource inject)
            implements Node {
    }

    private record SelfNode(BindingKey key, String fieldName) implements Node {
    }

    private record MultibindingNode(BindingKey key, Multibinding multibinding) implements Node {
    }

    // ------------------------------------------------------------------ plan

    /**
     * The whole analysis, kept apart from the writing: every string the file contains is computed
     * here (which also fills the {@link TypeFormatter}'s import set), then {@link #render} lays it
     * out. A shape outside the ported subset raises {@link EmitRefusal} instead of a guess.
     */
    private static final class Plan {

        private final ComponentGraph graph;
        private final ComponentSource component;
        private final TypeFormatter fmt;
        private final EmitterSupport.NameAllocator fieldNames = new EmitterSupport.NameAllocator();
        private final EmitterSupport.NameAllocator methodNames = new EmitterSupport.NameAllocator();

        private final Map<String, InjectSource> injectByFqn = new LinkedHashMap<>();
        private final Map<BindingKey, Node> nodesByKey = new LinkedHashMap<>();
        private final Map<Node, InitState> state = new IdentityHashMap<>();
        private boolean delegateUsed;
        private final Map<String, String> declarationByFieldName = new LinkedHashMap<>();
        private final List<String> fieldOrder = new ArrayList<>();
        private final List<String> assignmentLines = new ArrayList<>();
        private final Map<ModuleSource, String> moduleFieldByModule = new LinkedHashMap<>();
        private final Map<Node, String> instanceFieldByNode = new LinkedHashMap<>();
        private final Map<Node, String> inlineMethodByNode = new LinkedHashMap<>();
        private final Map<MultibindingNode, String> helperNameByNode = new LinkedHashMap<>();
        private final Map<MultibindingNode, String> setFieldNameByNode = new LinkedHashMap<>();

        private final List<String> constructorParams = new ArrayList<>();
        private final List<String> initializeParams = new ArrayList<>();
        private final List<List<String>> helperMethods = new ArrayList<>();
        private final List<List<String>> chunks = new ArrayList<>();
        private final List<String> getterLines = new ArrayList<>();

        private String selfFieldName;
        private String selfExpression;

        private Plan(ComponentGraph graph) {
            this.graph = graph;
            this.component = graph.component();
            this.fmt = new TypeFormatter(component.packageName());
            for (InjectSource inject : graph.reachedConstructorTypes()) {
                injectByFqn.put(inject.fqn(), inject);
            }
        }

        void analyze() {
            complete();
            planMultibindings();
            planModuleFields();
            planBuilder();
            planGetters();
            planHelperMethods();
            planChunks();
        }

        // ------------------------------------------------------------ ordering

        /**
         * One field's initialization state — the port of Dagger 2.55's
         * {@code FrameworkFieldInitializer.InitializationState}.
         */
        private enum InitState {
            /** The field has not been referenced yet. */
            UNINITIALIZED,
            /** The field's dependencies are being set up; a reference now delegates it. */
            INITIALIZING,
            /** The field holds a {@code DelegateFactory}; the real provider follows later. */
            DELEGATED,
            /** The field is set to its real provider. */
            INITIALIZED
        }

        /**
         * The demand-driven equivalent of Dagger's {@code FrameworkFieldInitializer.memberSelect()}:
         * the first reference marks the node INITIALIZING and builds its creation expression —
         * which initializes the dependencies first, so a normal field's declaration and assignment
         * are emitted post-order, after all of its dependencies. A reference while the node is
         * still INITIALIZING is a back edge onto the node itself: the field is declared and
         * assigned {@code new DelegateFactory<>()} right there and the node turns DELEGATED; when
         * the node's subtree unwinds, the real provider is installed with an inline
         * {@code setDelegate} line — after the node's last dependency, in the emission stream
         * (the oracle's {@code setDelegate} positions).
         */
        private void initializeNode(Node node) {
            if (node instanceof MultibindingNode multibinding) {
                initializeMultibinding(multibinding);
                return;
            }
            InitState current = state.getOrDefault(node, InitState.UNINITIALIZED);
            if (current == InitState.INITIALIZING) {
                // A back edge onto the node itself: declare and delegate at this point.
                declareField(fieldName(node), fieldDeclaration(node));
                assignmentLines.add("this." + fieldName(node)
                        + " = new DelegateFactory<>();");
                delegateUsed = true;
                state.put(node, InitState.DELEGATED);
                return;
            }
            if (current != InitState.UNINITIALIZED) {
                return; // DELEGATED / INITIALIZED: the field already exists.
            }
            state.put(node, InitState.INITIALIZING);
            // Build the creation expression first: initializing the dependencies emits their
            // declarations and assignments before this node's own (Dagger builds the creation
            // expression before getOrCreateField, post-order).
            String expression = realExpression(node);
            if (state.get(node) == InitState.DELEGATED) {
                // The node was re-referenced inside its own subtree: install the real provider
                // now, inline, right after its last dependency.
                assignmentLines.add("DelegateFactory.setDelegate(" + fieldName(node) + ", "
                        + expression + ");");
            } else {
                declareField(fieldName(node), fieldDeclaration(node));
                assignmentLines.add("this." + fieldName(node) + " = " + expression + ";");
            }
            state.put(node, InitState.INITIALIZED);
        }

        private void initializeMultibinding(MultibindingNode multibinding) {
            InitState current = state.getOrDefault(multibinding, InitState.UNINITIALIZED);
            if (current == InitState.INITIALIZING) {
                throw new EmitRefusal("multibinding_cycle",
                        "multibinding " + multibinding.key().display()
                                + " is referenced while being initialized; a delegated"
                                + " multibinding has no oracle shape in this tree");
            }
            if (current != InitState.UNINITIALIZED) {
                return;
            }
            state.put(multibinding, InitState.INITIALIZING);
            // The block emits the contribution dependencies' lines first (post-order inside
            // contributionExpression), then the contribution field, then the set field.
            planMultibindingFields(multibinding);
            state.put(multibinding, InitState.INITIALIZED);
        }

        private String fieldDeclaration(Node node) {
            return "private " + providerType(node.key().typeFqn()) + " "
                    + fieldName(node) + ";";
        }

        /**
         * Registers a field declaration at emission time — the declaration order is the
         * recursion's emission order: a normal field after all of its dependencies (Dagger
         * registers getOrCreateField after building the creation expression), a delegated field
         * at its placeholder moment, a multibinding's contribution and set fields inside its
         * block.
         */
        private void declareField(String fieldName, String declaration) {
            declarationByFieldName.put(fieldName, declaration);
            fieldOrder.add(fieldName);
        }

        /**
         * Registers the set field of a multibinding whose block is being emitted — the set field
         * is declared with its block, after its latest dependency's declaration.
         */
        private void ensureSetField(MultibindingNode multibinding) {
            String setFieldName = setFieldNameOf(multibinding);
            declareField(setFieldName,
                    "private " + providerType("java.util.Set<" + elementFqn(multibinding.key().typeFqn()) + ">")
                            + " " + setFieldName + ";");
        }


        // ------------------------------------------------------------ cycles

        /**
         * The root walk: every accessor's binding is initialized in declaration order (the golden
         * fixtures pin the field declaration order), each driving the recursive emission above.
         * An accessor-read multibinding's root initializes the contribution's dependencies
         * (initializeMultibindingRoot) but never its block — the block belongs to the first
         * consuming binding's hook, or to the helper method for a read-only set. The component's
         * self-expression must exist before any SelfNode is initialized.
         */
        private void complete() {
            if (graph.selfInjected()) {
                selfFieldName = fieldNames.allocate(EmitterSupport.decapitalize(
                        component.simpleName() + "Impl"));
                selfExpression = "InstanceFactory.create((" + fmt.format(component.fqn()) + ") "
                        + selfFieldName + ")";
                fmt.add(INSTANCE_FACTORY);
            }
            for (AccessorSource accessor : component.accessors()) {
                Node node = resolve(BindingKey.of(accessor.typeFqn()), accessor.name());
                if (node instanceof MultibindingNode multibinding) {
                    initializeMultibindingRoot(multibinding);
                    continue;
                }
                initializeNode(node);
            }
        }

        /**
         * The root walk of an accessor-read multibinding: the contribution's dependencies are
         * initialized here, in parameter order — the oracle assigns the bindings that exist only
         * inside the set (DaggerMainAppComponent's chatBotWorkerProvider for initializers()) at
         * their root's position, so skipping the root would leave the private helper method
         * naming fields nobody declares. The block itself is never emitted here: a consumed
         * set's block goes where its first consumer captures the field name, and a read-only
         * set's contribution goes through the helper method (planHelperMethods). Dependencies an
         * earlier root already initialized are left untouched.
         *
         * <p>One exception: a plain (unwrapped) parameter whose binding is an unscoped constructor
         * type is rendered by the helper through its private inline method, so the root walk
         * never requests its provider field. For a consumed set the field materialises with the
         * contribution block instead — contributionExpression initializes what it names, and the
         * oracle's rpcReloadIvrProvider is declared and assigned directly before
         * rpcContribProvider (DaggerMainAppComponent L1223/L1648), not at the root's parameter
         * position. For a read-only set it gets no field at all. A wrapped parameter (Lazy /
         * Provider) reads the field itself, so it is still initialized here.
         */
        private void initializeMultibindingRoot(MultibindingNode multibinding) {
            for (Multibinding.Contribution contribution
                    : multibinding.multibinding().contributions()) {
                for (ParameterSource parameter : contribution.provides().parameters()) {
                    Node dependency = resolveParameter(parameter);
                    if (parameter.wrapper() == null && isInlineConstructed(dependency)) {
                        continue;
                    }
                    initializeNode(dependency);
                }
            }
        }

        /**
         * The port's inline-rendering rule: a plain unscoped constructor-injected dependency of a
         * multibinding contribution is constructed by a private method instead of through its
         * provider field (the oracle's rpcReloadIvr()). Shared by the root walk (which must not
         * request the field), the inline-method planning (planMultibindings) and the helper
         * emission (planHelperMethods).
         */
        private static boolean isInlineConstructed(Node dependency) {
            return dependency instanceof ConstructorNode constructor
                    && !constructor.inject().singleton();
        }

        // ------------------------------------------------------------ resolution

        private Node resolveParameter(ParameterSource parameter) {
            String typeFqn = parameter.wrapperInnerTypeFqn() != null
                    ? parameter.wrapperInnerTypeFqn()
                    : parameter.typeFqn();
            return resolve(BindingKey.of(typeFqn, parameter.qualifier()), parameter.name());
        }

        private Node resolve(BindingKey key) {
            return resolve(key, null);
        }

        private Node resolve(BindingKey key, String requester) {
            Node cached = nodesByKey.get(key);
            if (cached != null) {
                return cached;
            }
            Binding binding = graph.reachedBindings().get(key);
            if (binding != null) {
                Node node = switch (binding) {
                    case Binding.Provides provides -> new ProvidesNode(key,
                            fieldNames.allocate(FactoryEmitter.frameworkFieldName(
                                    provides.provides().name())),
                            provides);
                    case Binding.Binds binds -> new BindsNode(key,
                            fieldNames.allocate(FactoryEmitter.frameworkFieldName(
                                    binds.binds().name())),
                            binds);
                    case Binding.Instance instance -> new InstanceNode(key,
                            fieldNames.allocate(FactoryEmitter.frameworkFieldName(
                                    instance.method().name())),
                            instance);
                };
                nodesByKey.put(key, node);
                return node;
            }
            Multibinding multibinding = graph.reachedMultibindings().get(key);
            if (multibinding != null) {
                MultibindingNode node = new MultibindingNode(key, multibinding);
                nodesByKey.put(key, node);
                return node;
            }
            if (!key.qualified()) {
                InjectSource inject = injectByFqn.get(key.typeFqn());
                if (inject != null) {
                    ConstructorNode node = new ConstructorNode(key,
                            fieldNames.allocate(FactoryEmitter.frameworkFieldName(
                                    EmitterSupport.decapitalize(inject.simpleName()))),
                            inject);
                    nodesByKey.put(key, node);
                    return node;
                }
                if (key.typeFqn().equals(component.fqn())) {
                    SelfNode node = new SelfNode(key, fieldNames.allocate(
                            FactoryEmitter.frameworkFieldName(
                                    EmitterSupport.decapitalize(component.simpleName()))));
                    nodesByKey.put(key, node);
                    return node;
                }
            }
            throw new EmitRefusal("unresolved_dependency",
                    "component " + component.fqn() + " cannot resolve " + key.display()
                            + (requester == null ? "" : " requested by " + requester)
                            + "; the graph assembler should have reported it");
        }

        // ------------------------------------------------------------ multibindings

        /**
         * One private contribution method per accessor-read multibinding, in accessor declaration
         * order (the oracle's rpcContrib() precedes appInit() because rpcMethods() is declared
         * first), plus the inline-construction methods their unscoped constructor dependencies
         * need. A multibinding with more than one contribution per key has no oracle shape in
         * this tree — refused.
         */
        private void planMultibindings() {
            for (AccessorSource accessor : component.accessors()) {
                Node node = resolve(BindingKey.of(accessor.typeFqn()), accessor.name());
                if (!(node instanceof MultibindingNode multibinding)) {
                    continue;
                }
                List<Multibinding.Contribution> contributions =
                        multibinding.multibinding().contributions();
                if (contributions.size() != 1) {
                    throw new EmitRefusal("multibinding_getter_shape",
                            "multibinding " + multibinding.key().display() + " of "
                                    + component.fqn() + " has " + contributions.size()
                                    + " contributions; the port emits the single-contribution"
                                    + " oracle shape only");
                }
                helperNameByNode.put(multibinding,
                        methodNames.allocate(contributions.get(0).provides().name()));
            }
            for (MultibindingNode multibinding : helperNameByNode.keySet()) {
                for (Multibinding.Contribution contribution
                        : multibinding.multibinding().contributions()) {
                    for (ParameterSource parameter : contribution.provides().parameters()) {
                        Node dependency = resolveParameter(parameter);
                        if (dependency instanceof ConstructorNode constructor
                                && !constructor.inject().singleton()) {
                            inlineMethodByNode.computeIfAbsent(constructor,
                                    ignored -> methodNames.allocate(
                                            EmitterSupport.decapitalize(
                                                    constructor.inject().simpleName())));
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ builder

        private void planBuilder() {
            for (ModuleSource module : graph.wiredModules()) {
                if (module.abstractModule()) {
                    // An abstract @Binds module is never instantiated; its factories are static.
                    if (moduleHasInstanceProvidesUsedByHelper(module)) {
                        throw new EmitRefusal("abstract_module_instance_provides",
                                "abstract module " + module.fqn() + " of " + component.fqn()
                                        + " has an instance @Provides used by a multibinding"
                                        + " contribution; the module is never instantiated");
                    }
                    continue;
                }
                String moduleName = EmitterSupport.decapitalize(module.simpleName());
                constructorParams.add(fmt.format(module.fqn()) + " " + moduleName + "Param");
                initializeParams.add("final " + fmt.format(module.fqn()) + " " + moduleName + "Param");
            }
            BuilderSource builder = component.builder();
            if (builder == null) {
                return;
            }
            for (BuilderMethodSource method : builder.methods()) {
                if (method.name().equals("build")) {
                    continue;
                }
                if (!method.bindsInstance() || method.instanceParameter() == null) {
                    throw new EmitRefusal("builder_setter_shape",
                            "builder method " + method.name() + " of " + builder.fqn()
                                    + " is neither @BindsInstance nor build(); the port emits the"
                                    + " @BindsInstance oracle shape only");
                }
                ParameterSource parameter = method.instanceParameter();
                String fieldName = EmitterSupport.decapitalize(method.name());
                constructorParams.add(fmt.format(parameter.typeFqn()) + " " + fieldName + "Param");
                initializeParams.add("final " + fmt.format(parameter.typeFqn()) + " "
                        + fieldName + "Param");
                BindingKey key = BindingKey.of(parameter.typeFqn(), parameter.qualifier());
                if (accessorReads(key)) {
                    // The accessor reads the value itself: the impl holds it as a field
                    // (DaggerOrgComponent's mainApp), not only as an InstanceFactory provider.
                    instanceFieldByNode.put(resolve(key, "builder"), fieldNames.allocate(fieldName));
                }
            }
        }

        private boolean accessorReads(BindingKey key) {
            return component.accessors().stream()
                    .anyMatch(accessor -> BindingKey.of(accessor.typeFqn()).equals(key));
        }

        private boolean moduleHasInstanceProvidesUsedByHelper(ModuleSource module) {
            for (MultibindingNode multibinding : helperNameByNode.keySet()) {
                for (Multibinding.Contribution contribution
                        : multibinding.multibinding().contributions()) {
                    if (contribution.module().fqn().equals(module.fqn())
                            && !contribution.provides().isStatic()) {
                        return true;
                    }
                }
            }
            return false;
        }

        // ------------------------------------------------------------ assignments

        /**
         * The module instance fields and the file-level imports. An instance {@code @Provides}
         * called from a private contribution method — or read by a component accessor as a
         * direct instance — needs the module instance outside the initialize methods
         * (DaggerMainAppComponent's mainModule); the initialize methods themselves address the
         * module through its {@code xxxParam} constructor parameter.
         * Runs after the emission, when the helper names are allocated.
         */
        private void planModuleFields() {
            for (ModuleSource module : graph.wiredModules()) {
                if (!module.abstractModule() && moduleUsedByHelper(module)) {
                    moduleFieldByModule.put(module, EmitterSupport.decapitalize(module.simpleName()));
                }
            }
            fmt.add(FactoryEmitter.PROVIDER);
            fmt.add(FactoryEmitter.PRECONDITIONS);
            fmt.add(FactoryEmitter.DAGGER_GENERATED);
            fmt.add(FactoryEmitter.GENERATED);
            if (delegateUsed) {
                fmt.add(DELEGATE_FACTORY);
            }
        }

        private boolean moduleUsedByHelper(ModuleSource module) {
            for (MultibindingNode multibinding : helperNameByNode.keySet()) {
                for (Multibinding.Contribution contribution
                        : multibinding.multibinding().contributions()) {
                    if (contribution.module().fqn().equals(module.fqn())
                            && !contribution.provides().isStatic()) {
                        return true;
                    }
                }
            }
            // An accessor reading an unscoped instance @Provides renders the module factory's
            // static helper call with the module field (the oracle's getThreadManager returns
            // MainModule_ProvideThreadManagerFactory.provideThreadManager(mainModule)), so the
            // module needs its instance field as well.
            for (AccessorSource accessor : component.accessors()) {
                Node node = resolve(BindingKey.of(accessor.typeFqn()), accessor.name());
                if (node instanceof ProvidesNode provides
                        && provides.binding().module().fqn().equals(module.fqn())
                        && !provides.binding().provides().singleton()
                        && !provides.binding().provides().isStatic()) {
                    return true;
                }
            }
            return false;
        }

        private void planMultibindingFields(MultibindingNode multibinding) {
            List<Multibinding.Contribution> contributions =
                    multibinding.multibinding().contributions();
            String elementFqn = elementFqn(multibinding.key().typeFqn());
            List<String> contributionFields = new ArrayList<>();
            for (Multibinding.Contribution contribution : contributions) {
                String fieldName = fieldNames.allocate(FactoryEmitter.frameworkFieldName(
                        contribution.provides().name()));
                contributionFields.add(fieldName);
                // Dagger builds the creation expression before registering the field (the
                // post-order rule initializeNode follows), so the dependencies' declarations
                // precede this one — the oracle declares ivrBLockBuilderContribProvider after
                // all 21 of its ivr*BlockBuilder dependencies, not before them.
                String expression = contributionExpression(contribution);
                declareField(fieldName, "private "
                        + providerType(contribution.provides().returnTypeFqn()) + " " + fieldName
                        + ";");
                assignmentLines.add("this." + fieldName + " = "
                        + wrapScoped(contribution.provides().singleton(), expression) + ";");
            }
            // Allocated on first reference: the emission is post-order, so a consumer's creation
            // expression names the set field only after initializeMultibinding emitted the block.
            String setFieldName = setFieldNameOf(multibinding);
            // SetFactory.builder(individualProviderSize, collectionProviderSize): the two sizes
            // pre-size the provider lists (the oracle's builder(0, 1) is one @ElementsIntoSet
            // contribution; an @IntoSet contribution adds an individual provider instead).
            int individualCount = 0;
            for (Multibinding.Contribution contribution : contributions) {
                if (!contribution.elementsIntoSet()) {
                    individualCount++;
                }
            }
            int collectionCount = contributions.size() - individualCount;
            StringBuilder setFactory = new StringBuilder("SetFactory.<" + fmt.format(elementFqn)
                    + ">builder(" + individualCount + ", " + collectionCount + ")");
            for (int i = 0; i < contributions.size(); i++) {
                Multibinding.Contribution contribution = contributions.get(i);
                setFactory.append(contribution.elementsIntoSet() ? ".addCollectionProvider("
                        : ".addProvider(").append(contributionFields.get(i)).append(')');
            }
            setFactory.append(".build()");
            if (!declarationByFieldName.containsKey(setFieldName)) {
                ensureSetField(multibinding);
            }
            assignmentLines.add("this." + setFieldName + " = " + setFactory + ";");
            fmt.add(SET_FACTORY);
        }

        private String fieldName(Node node) {
            return switch (node) {
                case ProvidesNode provides -> provides.fieldName();
                case BindsNode binds -> binds.fieldName();
                case InstanceNode instance -> instance.fieldName();
                case ConstructorNode constructor -> constructor.fieldName();
                case SelfNode self -> self.fieldName();
                case MultibindingNode multibinding -> setFieldNameOf(multibinding);
            };
        }

        private String setFieldNameOf(MultibindingNode multibinding) {
            String setFieldName = setFieldNameByNode.get(multibinding);
            if (setFieldName == null) {
                // Allocate on first reference: post-order emission guarantees the block runs
                // before any consumer names the field, but keep the lazy cache safe for every
                // caller (helpers, getters, setDelegate values).
                setFieldName = fieldNames.allocate(
                        setFieldNameBase(elementFqn(multibinding.key().typeFqn())));
                setFieldNameByNode.put(multibinding, setFieldName);
            }
            return setFieldName;
        }

        /** The real provider expression of a node (the initialize line or the setDelegate value). */
        private String realExpression(Node node) {
            return switch (node) {
                case ProvidesNode provides -> wrapScoped(provides.binding().provides().singleton(),
                        providesExpression(provides));
                case BindsNode binds -> wrapScoped(binds.binding().binds().singleton(),
                        bindsExpression(binds));
                case ConstructorNode constructor ->
                        wrapScoped(constructor.inject().singleton(),
                                constructorExpression(constructor));
                case InstanceNode instance -> {
                    fmt.add(INSTANCE_FACTORY);
                    yield "InstanceFactory.create("
                            + EmitterSupport.decapitalize(instance.binding().method().name())
                            + "Param)";
                }
                case SelfNode self -> selfExpression;
                case MultibindingNode multibinding -> {
                    // Unreachable: initializeNode routes multibindings to initializeMultibinding
                    // (their fields are a contribution block, not a provider expression). Kept
                    // as a guard against future refactors.
                    throw new EmitRefusal("multibinding_real_expression",
                            "multibinding " + multibinding.key().display()
                                    + " reached realExpression; multibindings are initialized"
                                    + " as contribution blocks and must not be delegated");
                }
            };
        }

        private String providesExpression(ProvidesNode provides) {
            ProvidesSource source = provides.binding().provides();
            ModuleSource module = provides.binding().module();
            List<String> arguments = new ArrayList<>();
            if (!source.isStatic()) {
                arguments.add(moduleArgument(module));
            }
            for (ParameterSource parameter : source.parameters()) {
                arguments.add(dependencyFieldInitialized(resolveParameter(parameter)));
            }
            return factoryCall(module, source.name(), arguments);
        }

        private String bindsExpression(BindsNode binds) {
            BindsSource source = binds.binding().binds();
            ModuleSource module = binds.binding().module();
            String argument = dependencyFieldInitialized(resolve(binds.binding().delegateKey()));
            return factoryCall(module, source.name(), List.of(argument));
        }

        private String constructorExpression(ConstructorNode constructor) {
            InjectSource inject = constructor.inject();
            fmt.format(inject.fqn() + "_Factory");
            List<String> arguments = new ArrayList<>();
            for (ParameterSource parameter : inject.constructorParameters()) {
                arguments.add(dependencyFieldInitialized(resolveParameter(parameter)));
            }
            return fmt.format(inject.fqn() + "_Factory") + ".create("
                    + String.join(", ", arguments) + ")";
        }

        private String contributionExpression(Multibinding.Contribution contribution) {
            ProvidesSource source = contribution.provides();
            List<String> arguments = new ArrayList<>();
            if (!source.isStatic()) {
                arguments.add(moduleArgument(contribution.module()));
            }
            for (ParameterSource parameter : source.parameters()) {
                arguments.add(dependencyFieldInitialized(resolveParameter(parameter)));
            }
            return factoryCall(contribution.module(), source.name(), arguments);
        }

        private String moduleArgument(ModuleSource module) {
            if (module.abstractModule()) {
                throw new EmitRefusal("abstract_module_instance_provides",
                        "abstract module " + module.fqn() + " has instance @Provides; the module"
                                + " is never instantiated");
            }
            return EmitterSupport.decapitalize(module.simpleName()) + "Param";
        }

        private String factoryCall(ModuleSource module, String methodName, List<String> arguments) {
            String factoryFqn = module.fqn() + "_" + capitalize(methodName) + "Factory";
            fmt.format(factoryFqn);
            return fmt.format(factoryFqn) + ".create(" + String.join(", ", arguments) + ")";
        }

        private String dependencyField(Node dependency) {
            return switch (dependency) {
                case MultibindingNode multibinding -> setFieldNameOf(multibinding);
                default -> fieldName(dependency);
            };
        }

        /**
         * Initializes a dependency — emitting its declaration and assignment (recursively) — and
         * returns its field name. Dagger builds a creation expression before the node's own
         * field, so a dependency is always set up before the expression captures its name.
         */
        private String dependencyFieldInitialized(Node dependency) {
            initializeNode(dependency);
            return dependencyField(dependency);
        }

        private String wrapScoped(boolean singleton, String expression) {
            if (singleton) {
                fmt.add(FactoryEmitter.DOUBLE_CHECK);
                return "DoubleCheck.provider(" + expression + ")";
            }
            return expression;
        }

        private String providerType(String typeFqn) {
            return "Provider<" + fmt.format(typeFqn) + ">";
        }

        private void planChunks() {
            for (int start = 0; start < assignmentLines.size(); start += CHUNK_SIZE) {
                chunks.add(new ArrayList<>(assignmentLines.subList(start,
                        Math.min(start + CHUNK_SIZE, assignmentLines.size()))));
            }
        }

        // ------------------------------------------------------------ getters

        private void planGetters() {
            for (AccessorSource accessor : component.accessors()) {
                Node node = resolve(BindingKey.of(accessor.typeFqn()), accessor.name());
                getterLines.add("@Override");
                getterLines.add("public " + fmt.format(accessor.typeFqn()) + " " + accessor.name()
                        + "() {");
                getterLines.add(getterBody(node, accessor));
                getterLines.add("}");
            }
        }

        private String getterBody(Node node, AccessorSource accessor) {
            return switch (node) {
                case InstanceNode instance -> {
                    String fieldName = instanceFieldByNode.get(instance);
                    if (fieldName == null) {
                        throw new EmitRefusal("instance_accessor_field",
                                "accessor " + accessor.name() + " of " + component.fqn()
                                        + " reads an @BindsInstance key with no planned field");
                    }
                    yield "return " + fieldName + ";";
                }
                case SelfNode self -> "return " + selfFieldName + ";";
                case MultibindingNode multibinding -> {
                    String helperName = helperNameByNode.get(multibinding);
                    if (helperName == null) {
                        throw new EmitRefusal("multibinding_getter_shape",
                                "accessor " + accessor.name() + " of " + component.fqn()
                                        + " reads a multibinding with no contribution method"
                                        + " planned");
                    }
                    Multibinding.Contribution contribution =
                            multibinding.multibinding().contributions().get(0);
                    String element = elementFqn(multibinding.key().typeFqn());
                    String wrapper = contribution.elementsIntoSet() ? "copyOf" : "of";
                    fmt.add(IMMUTABLE_SET);
                    yield "return ImmutableSet.<" + fmt.format(element) + ">" + wrapper + "("
                            + helperName + "());";
                }
                case ProvidesNode provides
                        when !provides.binding().provides().singleton() ->
                        // An unscoped @Provides requested as an instance: Dagger invokes the
                        // module factory's static helper directly instead of the provider
                        // field (the oracle's getThreadManager returns
                        // MainModule_ProvideThreadManagerFactory.provideThreadManager(mainModule)).
                        "return " + providesInstanceExpression(provides) + ";";
                default -> "return " + fieldName(node) + ".get();";
            };
        }

        // ------------------------------------------------------------ helpers

        /**
         * The private methods between the constructor and the initialize chunks: for every read
         * multibinding, the inline-construction methods of its unscoped constructor dependencies
         * (the oracle's {@code rpcReloadIvr()}) and then the contribution method itself, calling
         * the factory's static helper with resolved values.
         */
        private void planHelperMethods() {
            Set<Node> inlineEmitted = Collections.newSetFromMap(new IdentityHashMap<>());
            for (MultibindingNode multibinding : helperNameByNode.keySet()) {
                Multibinding.Contribution contribution =
                        multibinding.multibinding().contributions().get(0);
                for (ParameterSource parameter : contribution.provides().parameters()) {
                    Node dependency = resolveParameter(parameter);
                    if (dependency instanceof ConstructorNode constructor
                            && !constructor.inject().singleton()
                            && inlineEmitted.add(constructor)) {
                        helperMethods.add(
                                inlineMethod(constructor, inlineMethodByNode.get(constructor)));
                    }
                }
                helperMethods.add(contributionMethod(multibinding, contribution,
                        helperNameByNode.get(multibinding)));
            }
        }

        private List<String> inlineMethod(ConstructorNode constructor, String methodName) {
            String type = fmt.format(constructor.inject().fqn());
            List<String> arguments = new ArrayList<>();
            for (ParameterSource parameter : constructor.inject().constructorParameters()) {
                arguments.add(instanceArgument(parameter));
            }
            List<String> lines = new ArrayList<>();
            lines.add("private " + type + " " + methodName + "() {");
            lines.add("return new " + type + "(" + String.join(", ", arguments) + ");");
            lines.add("}");
            return lines;
        }

        private List<String> contributionMethod(MultibindingNode multibinding,
                                                Multibinding.Contribution contribution,
                                                String methodName) {
            ProvidesSource source = contribution.provides();
            String elementFqn = elementFqn(multibinding.key().typeFqn());
            String returnType = contribution.elementsIntoSet()
                    ? fmt.format("java.util.Set<" + elementFqn + ">")
                    : fmt.format(elementFqn);
            List<String> arguments = new ArrayList<>();
            if (!source.isStatic()) {
                String moduleField = moduleFieldByModule.get(contribution.module());
                if (moduleField == null) {
                    throw new EmitRefusal("module_field_missing",
                            "instance contribution " + contribution.display()
                                    + " has no planned module field");
                }
                arguments.add(moduleField);
            }
            for (ParameterSource parameter : source.parameters()) {
                arguments.add(instanceArgument(parameter));
            }
            String factoryFqn = contribution.module().fqn() + "_" + capitalize(source.name())
                    + "Factory";
            fmt.format(factoryFqn);
            List<String> lines = new ArrayList<>();
            lines.add("private " + returnType + " " + methodName + "() {");
            lines.add("return " + fmt.format(factoryFqn) + "." + source.name() + "("
                    + String.join(", ", arguments) + ");");
            lines.add("}");
            return lines;
        }

        /**
         * The direct-instance expression Dagger renders for an unscoped {@code @Provides}
         * binding requested as an instance — a component getter body, a contribution-method
         * argument or an inline-method argument. {@code
         * ProvisionBindingRepresentation.usesDirectInstanceExpression} picks it whenever the
         * binding needs no caching: the module factory's static helper is invoked directly
         * ({@code FactoryClass.methodName(moduleField, dependencies...)}) instead of the
         * provider field's {@code get()} — the oracle's {@code appInit} calls {@code
         * MainModule_ProvideThreadManagerFactory.provideThreadManager(mainModule)} for its
         * thread-manager argument, and {@code getThreadManager} returns the same call. The
         * module instance is addressed through its field; each dependency is rendered by
         * {@link #instanceArgument}.
         */
        private String providesInstanceExpression(ProvidesNode provides) {
            ProvidesSource source = provides.binding().provides();
            ModuleSource module = provides.binding().module();
            List<String> arguments = new ArrayList<>();
            if (!source.isStatic()) {
                String moduleField = moduleFieldByModule.get(module);
                if (moduleField == null) {
                    throw new EmitRefusal("module_field_missing",
                            "instance @Provides " + source.name() + " of " + component.fqn()
                                    + " is rendered as a direct instance but its module has no"
                                    + " planned instance field");
                }
                arguments.add(moduleField);
            }
            for (ParameterSource parameter : source.parameters()) {
                arguments.add(instanceArgument(parameter));
            }
            String factoryFqn = module.fqn() + "_" + capitalize(source.name()) + "Factory";
            fmt.format(factoryFqn);
            return fmt.format(factoryFqn) + "." + source.name() + "("
                    + String.join(", ", arguments) + ")";
        }

        /**
         * One dependency argument of a direct-instance expression, rendered as Dagger renders
         * an instance request: a wrapper parameter captures the provider field lazily, an
         * unscoped constructor dependency calls its planned inline method, an unscoped {@code
         * @Provides} dependency recurses into its own factory helper call, and anything else
         * (scoped bindings, multibinding sets) reads through {@code field.get()}.
         */
        private String instanceArgument(ParameterSource parameter) {
            Node dependency = resolveParameter(parameter);
            if (parameter.wrapper() != null) {
                fmt.add(FactoryEmitter.DOUBLE_CHECK);
                return "DoubleCheck.lazy(" + dependencyField(dependency) + ")";
            }
            if (dependency instanceof ConstructorNode constructor
                    && inlineMethodByNode.containsKey(constructor)) {
                return inlineMethodByNode.get(constructor) + "()";
            }
            if (dependency instanceof ProvidesNode depProvides
                    && !depProvides.binding().provides().singleton()) {
                return providesInstanceExpression(depProvides);
            }
            return dependencyField(dependency) + ".get()";
        }

        // ------------------------------------------------------------ render

        EmittedFile render() {
            analyze();
            JavaSourceWriter w = EmitterSupport.writer();
            String className = "Dagger" + component.simpleName();
            String implName = component.simpleName() + "Impl";
            String componentType = fmt.format(component.fqn());
            EmitterSupport.writeHeader(w, component.packageName(), fmt.imports());
            EmitterSupport.writeComponentAnnotations(w);
            w.line("public final class " + className + " {");
            w.indent();
            w.line("private " + className + "() {");
            w.line("}");
            w.blank();
            if (component.builder() == null) {
                writeDefaultBuilder(w, implName, componentType);
            } else {
                writeComponentBuilder(w, implName, componentType);
            }
            w.blank();
            w.line("private static final class " + implName + " implements " + componentType + " {");
            w.indent();
            writeImplFields(w, implName);
            writeConstructor(w, implName);
            for (List<String> helper : helperMethods) {
                writeMethodLines(w, helper);
                w.blank();
            }
            for (int i = 0; i < chunks.size(); i++) {
                w.line("@SuppressWarnings(\"unchecked\")");
                for (String line : wrapSignature("private void " + initializeName(i) + "(",
                        initializeParams, ") {")) {
                    w.line(line);
                }
                w.indent();
                for (String assignment : chunks.get(i)) {
                    w.line(assignment);
                }
                w.unindent();
                w.line("}");
                w.blank();
            }
            for (int i = 0; i < getterLines.size(); i += 4) {
                w.line(getterLines.get(i));
                w.line(getterLines.get(i + 1));
                w.indent();
                w.line(getterLines.get(i + 2));
                w.unindent();
                w.line(getterLines.get(i + 3));
                if (i + 4 < getterLines.size()) {
                    w.blank();
                }
            }
            w.unindent();
            w.line("}");
            w.unindent();
            w.line("}");
            return new EmittedFile(component.packageName(), className + ".java", w.finish());
        }

        private void writeImplFields(JavaSourceWriter w, String implName) {
            for (Map.Entry<ModuleSource, String> entry : moduleFieldByModule.entrySet()) {
                w.line("private final " + fmt.format(entry.getKey().fqn()) + " " + entry.getValue()
                        + ";");
                w.blank();
            }
            for (Map.Entry<Node, String> entry : instanceFieldByNode.entrySet()) {
                InstanceNode instance = (InstanceNode) entry.getKey();
                w.line("private final " + fmt.format(instance.key().typeFqn()) + " "
                        + entry.getValue() + ";");
                w.blank();
            }
            if (selfFieldName != null) {
                w.line("private final " + implName + " " + selfFieldName + " = this;");
                w.blank();
            }
            // The declaration order follows the fields' first references (the oracle's shape),
            // not the assignment order; set fields nobody referenced follow, deterministically.
            // Every registration in declarationByFieldName also appends to fieldOrder, so the
            // order list is the complete, duplicate-free emission sequence.
            for (String fieldName : fieldOrder) {
                w.line(declarationByFieldName.get(fieldName));
                w.blank();
            }
        }

        private void writeConstructor(JavaSourceWriter w, String implName) {
            for (String line : wrapSignature("private " + implName + "(", constructorParams,
                    ") {")) {
                w.line(line);
            }
            w.indent();
            for (Map.Entry<Node, String> entry : instanceFieldByNode.entrySet()) {
                InstanceNode instance = (InstanceNode) entry.getKey();
                w.line("this." + entry.getValue() + " = "
                        + EmitterSupport.decapitalize(instance.binding().method().name())
                        + "Param;");
            }
            for (Map.Entry<ModuleSource, String> entry : moduleFieldByModule.entrySet()) {
                w.line("this." + entry.getValue() + " = "
                        + EmitterSupport.decapitalize(entry.getKey().simpleName()) + "Param;");
            }
            List<String> paramNames = constructorParams.stream()
                    .map(FactoryEmitter::variableName).toList();
            for (int i = 0; i < chunks.size(); i++) {
                w.line(initializeName(i) + "(" + String.join(", ", paramNames) + ");");
            }
            w.blank();
            w.unindent();
            w.line("}");
            w.blank();
        }

        private void writeDefaultBuilder(JavaSourceWriter w, String implName,
                                         String componentType) {
            w.line("public static Builder builder() {");
            w.indent();
            w.line("return new Builder();");
            w.unindent();
            w.line("}");
            w.blank();
            w.line("public static " + componentType + " create() {");
            w.indent();
            w.line("return new Builder().build();");
            w.unindent();
            w.line("}");
            w.blank();
            w.line("public static final class Builder {");
            w.indent();
            List<ModuleSource> concreteModules = graph.wiredModules().stream()
                    .filter(module -> !module.abstractModule()).toList();
            for (ModuleSource module : concreteModules) {
                w.line("private " + fmt.format(module.fqn()) + " "
                        + EmitterSupport.decapitalize(module.simpleName()) + ";");
                w.blank();
            }
            w.line("private Builder() {");
            w.line("}");
            w.blank();
            for (ModuleSource module : concreteModules) {
                String moduleName = EmitterSupport.decapitalize(module.simpleName());
                w.line("public Builder " + moduleName + "(" + fmt.format(module.fqn()) + " "
                        + moduleName + ") {");
                w.indent();
                w.line("this." + moduleName + " = Preconditions.checkNotNull(" + moduleName + ");");
                w.line("return this;");
                w.unindent();
                w.line("}");
                w.blank();
            }
            w.line("public " + componentType + " build() {");
            w.indent();
            for (ModuleSource module : concreteModules) {
                String moduleName = EmitterSupport.decapitalize(module.simpleName());
                w.line("if (" + moduleName + " == null) {");
                w.indent();
                w.line("this." + moduleName + " = new " + fmt.format(module.fqn()) + "();");
                w.unindent();
                w.line("}");
            }
            if (!concreteModules.isEmpty()) {
                w.blank();
            }
            List<String> moduleNames = concreteModules.stream()
                    .map(module -> EmitterSupport.decapitalize(module.simpleName())).toList();
            w.line("return new " + implName + "(" + String.join(", ", moduleNames) + ");");
            w.unindent();
            w.line("}");
            w.unindent();
            w.line("}");
        }

        private void writeComponentBuilder(JavaSourceWriter w, String implName,
                                           String componentType) {
            w.line("public static " + componentType + ".Builder builder() {");
            w.indent();
            w.line("return new Builder();");
            w.unindent();
            w.line("}");
            w.blank();
            w.line("private static final class Builder implements " + componentType
                    + ".Builder {");
            w.indent();
            List<BuilderMethodSource> instanceMethods = component.builder().methods().stream()
                    .filter(BuilderMethodSource::bindsInstance).toList();
            for (BuilderMethodSource method : instanceMethods) {
                ParameterSource parameter = method.instanceParameter();
                w.line("private " + fmt.format(parameter.typeFqn()) + " "
                        + EmitterSupport.decapitalize(method.name()) + ";");
                w.blank();
            }
            for (BuilderMethodSource method : instanceMethods) {
                ParameterSource parameter = method.instanceParameter();
                String fieldName = EmitterSupport.decapitalize(method.name());
                w.line("@Override");
                w.line("public Builder " + method.name() + "(" + fmt.format(parameter.typeFqn())
                        + " " + parameter.name() + ") {");
                w.indent();
                w.line("this." + fieldName + " = Preconditions.checkNotNull(" + parameter.name()
                        + ");");
                w.line("return this;");
                w.unindent();
                w.line("}");
                w.blank();
            }
            w.line("@Override");
            w.line("public " + componentType + " build() {");
            w.indent();
            for (BuilderMethodSource method : instanceMethods) {
                ParameterSource parameter = method.instanceParameter();
                w.line("Preconditions.checkBuilderRequirement("
                        + EmitterSupport.decapitalize(method.name()) + ", "
                        + fmt.format(parameter.typeFqn()) + ".class);");
            }
            List<String> arguments = new ArrayList<>();
            for (ModuleSource module : graph.wiredModules()) {
                if (!module.abstractModule()) {
                    arguments.add("new " + fmt.format(module.fqn()) + "()");
                }
            }
            for (BuilderMethodSource method : instanceMethods) {
                arguments.add(EmitterSupport.decapitalize(method.name()));
            }
            w.line("return new " + implName + "(" + String.join(", ", arguments) + ");");
            w.unindent();
            w.line("}");
            w.unindent();
            w.line("}");
        }

        private static void writeMethodLines(JavaSourceWriter w, List<String> lines) {
            w.line(lines.get(0));
            w.indent();
            w.line(lines.get(1));
            w.unindent();
            w.line(lines.get(2));
        }

        private static String initializeName(int index) {
            return index == 0 ? "initialize" : "initialize" + (index + 1);
        }

        /** The constructor/initialize signature, wrapped past 100 columns like the oracle. */
        private static List<String> wrapSignature(String head, List<String> parameters,
                                                 String tail) {
            List<String> lines = new ArrayList<>();
            StringBuilder line = new StringBuilder(head);
            for (int i = 0; i < parameters.size(); i++) {
                String token = parameters.get(i) + (i < parameters.size() - 1 ? "," : "");
                if (line.length() == head.length()) {
                    line.append(token);
                    continue;
                }
                if (line.length() + MEMBER_INDENT + token.length() + 1 > WRAP_WIDTH) {
                    lines.add(line.toString());
                    line = new StringBuilder(WRAP_CONTINUATION + token);
                } else {
                    line.append(' ').append(token);
                }
            }
            line.append(tail);
            lines.add(line.toString());
            return lines;
        }
    }

    // ---------------------------------------------------------------- utilities

    private static String elementFqn(String setFqn) {
        String prefix = "java.util.Set<";
        if (setFqn.startsWith(prefix) && setFqn.endsWith(">")) {
            return setFqn.substring(prefix.length(), setFqn.length() - 1);
        }
        throw new EmitRefusal("multibinding_shape",
                "multibinding key " + setFqn + " is not a java.util.Set type");
    }

    /**
     * The oracle's set-field name: {@code setOf} + the element description, then the suffix rule
     * of {@code FrameworkField.frameworkFieldName} — {@code Provider} is appended unless the base
     * name already ends with it, so the oracle's {@code Pair<String, ReportProvider>} element
     * reads {@code setOfPairOfStringAndReportProvider}, not one with two suffixes. A
     * {@code Pair<A, B>} element reads {@code PairOfAAndB}; any other element reads as its last
     * segment.
     */
    private static String setFieldNameBase(String elementFqn) {
        List<String> arguments = typeArguments(elementFqn);
        String base;
        if (arguments != null && arguments.size() == 2
                && lastSegment(leadingType(elementFqn)).equals("Pair")) {
            base = "setOfPairOf" + lastSegment(arguments.get(0)) + "And"
                    + lastSegment(arguments.get(1));
        } else {
            base = "setOf" + lastSegment(elementFqn);
        }
        return FactoryEmitter.frameworkFieldName(base);
    }

    private static String leadingType(String typeText) {
        int open = typeText.indexOf('<');
        return open < 0 ? typeText : typeText.substring(0, open);
    }

    private static String lastSegment(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    private static List<String> typeArguments(String text) {
        int open = text.indexOf('<');
        if (open < 0) {
            return null;
        }
        int depth = 0;
        int close = -1;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
                if (depth == 0) {
                    close = i;
                    break;
                }
            }
        }
        if (close != text.length() - 1) {
            return null;
        }
        String inner = text.substring(open + 1, close);
        List<String> arguments = new ArrayList<>();
        depth = 0;
        int start = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                arguments.add(inner.substring(start, i).trim());
                start = i + 1;
            }
        }
        arguments.add(inner.substring(start).trim());
        return arguments;
    }

    private static String capitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}