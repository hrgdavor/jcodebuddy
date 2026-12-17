package demo;

import com.google.common.collect.ImmutableSet;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
import dagger.internal.InstanceFactory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.SetFactory;
import java.util.Set;
import javax.annotation.processing.Generated;

@DaggerGenerated
@Generated(
  value = "dagger.internal.codegen.ComponentProcessor",
  comments = "https://dagger.dev"
)
@SuppressWarnings({
  "unchecked",
  "rawtypes",
  "KotlinInternal",
  "KotlinInternalInJava",
  "cast",
  "deprecation",
  "nullness:initialization.field.uninitialized"
})
public final class DaggerGraphComponent {
  private DaggerGraphComponent() {
  }

  public static GraphComponent.Builder builder() {
    return new Builder();
  }

  private static final class Builder implements GraphComponent.Builder {
    private Long orgId;

    private Note note;

    @Override
    public Builder orgId(Long orgId) {
      this.orgId = Preconditions.checkNotNull(orgId);
      return this;
    }

    @Override
    public Builder note(Note note) {
      this.note = Preconditions.checkNotNull(note);
      return this;
    }

    @Override
    public GraphComponent build() {
      Preconditions.checkBuilderRequirement(orgId, Long.class);
      Preconditions.checkBuilderRequirement(note, Note.class);
      return new GraphComponentImpl(new GraphModule(), orgId, note);
    }
  }

  private static final class GraphComponentImpl implements GraphComponent {
    private final Note note;

    private final GraphComponentImpl graphComponentImpl = this;

    private Provider<Tag> provideTagProvider;

    private Provider<Service> serviceProvider;

    private Provider<String> labelProvider;

    private Provider<Set<String>> setOfStringProvider;

    private Provider<String> joinProvider;

    private Provider<Widget> provideWidgetProvider;

    private Provider<MarkerImpl> markerImplProvider;

    private Provider<Marker> bindMarkerProvider;

    private Provider<Long> orgIdProvider;

    private Provider<OrgContext> orgContextProvider;

    private Provider<GraphComponent> graphComponentProvider;

    private Provider<ComponentAware> componentAwareProvider;

    private Provider<Note> noteProvider;

    private GraphComponentImpl(GraphModule graphModuleParam, Long orgIdParam, Note noteParam) {
      this.note = noteParam;
      initialize(graphModuleParam, orgIdParam, noteParam);

    }

    private String label() {
      return GraphModule_LabelFactory.label();
    }

    private Set<Tag> tagSet() {
      return GraphModule_TagSetFactory.tagSet();
    }

    @SuppressWarnings("unchecked")
    private void initialize(final GraphModule graphModuleParam, final Long orgIdParam,
        final Note noteParam) {
      this.provideTagProvider = DoubleCheck.provider(GraphModule_ProvideTagFactory.create(graphModuleParam));
      this.serviceProvider = Service_Factory.create(provideTagProvider);
      this.labelProvider = GraphModule_LabelFactory.create();
      this.setOfStringProvider = SetFactory.<String>builder(1, 0).addProvider(labelProvider).build();
      this.joinProvider = DoubleCheck.provider(GraphModule_JoinFactory.create(graphModuleParam, setOfStringProvider));
      this.provideWidgetProvider = DoubleCheck.provider(GraphModule_ProvideWidgetFactory.create(graphModuleParam, serviceProvider, provideTagProvider, joinProvider));
      this.markerImplProvider = MarkerImpl_Factory.create();
      this.bindMarkerProvider = DoubleCheck.provider(GraphBindModule_BindMarkerFactory.create(markerImplProvider));
      this.orgIdProvider = InstanceFactory.create(orgIdParam);
      this.orgContextProvider = DoubleCheck.provider(GraphModule_OrgContextFactory.create(graphModuleParam, orgIdProvider));
      this.graphComponentProvider = InstanceFactory.create((GraphComponent) graphComponentImpl);
      this.componentAwareProvider = ComponentAware_Factory.create(graphComponentProvider);
      this.noteProvider = InstanceFactory.create(noteParam);
    }

    @Override
    public Widget widget() {
      return provideWidgetProvider.get();
    }

    @Override
    public Set<String> labels() {
      return ImmutableSet.<String>of(label());
    }

    @Override
    public Set<Tag> tags() {
      return ImmutableSet.<Tag>copyOf(tagSet());
    }

    @Override
    public Marker marker() {
      return bindMarkerProvider.get();
    }

    @Override
    public OrgContext orgContext() {
      return orgContextProvider.get();
    }

    @Override
    public ComponentAware componentAware() {
      return componentAwareProvider.get();
    }

    @Override
    public Note note() {
      return note;
    }
  }
}
