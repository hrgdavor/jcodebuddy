package demo;

import com.google.common.collect.ImmutableSet;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
import dagger.internal.InstanceFactory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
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
public final class DaggerRunnableComponent {
  private DaggerRunnableComponent() {
  }

  public static RunnableComponent.Builder builder() {
    return new Builder();
  }

  private static final class Builder implements RunnableComponent.Builder {
    private Long orgId;

    private String name;

    @Override
    public Builder orgId(Long orgId) {
      this.orgId = Preconditions.checkNotNull(orgId);
      return this;
    }

    @Override
    public Builder name(String name) {
      this.name = Preconditions.checkNotNull(name);
      return this;
    }

    @Override
    public RunnableComponent build() {
      Preconditions.checkBuilderRequirement(orgId, Long.class);
      Preconditions.checkBuilderRequirement(name, String.class);
      return new RunnableComponentImpl(new RunnableModule(), orgId, name);
    }
  }

  private static final class RunnableComponentImpl implements RunnableComponent {
    private final RunnableModule runnableModule;

    private Provider<Long> orgIdProvider;

    private Provider<OrgContext> orgContextProvider;

    private Provider<String> nameProvider;

    private Provider<NamedThing> namedThingProvider;

    private Provider<Widget> widgetProvider;

    private RunnableComponentImpl(RunnableModule runnableModuleParam, Long orgIdParam,
        String nameParam) {
      this.runnableModule = runnableModuleParam;
      initialize(runnableModuleParam, orgIdParam, nameParam);

    }

    private String shout() {
      return RunnableModule_ShoutFactory.shout(runnableModule, orgContextProvider.get());
    }

    private Set<Tag> tagSet() {
      return RunnableModule_TagSetFactory.tagSet();
    }

    @SuppressWarnings("unchecked")
    private void initialize(final RunnableModule runnableModuleParam, final Long orgIdParam,
        final String nameParam) {
      this.orgIdProvider = InstanceFactory.create(orgIdParam);
      this.orgContextProvider = DoubleCheck.provider(RunnableModule_OrgContextFactory.create(runnableModuleParam, orgIdProvider));
      this.nameProvider = InstanceFactory.create(nameParam);
      this.namedThingProvider = NamedThing_Factory.create(nameProvider);
      this.widgetProvider = DoubleCheck.provider(Widget_Factory.create(orgContextProvider, namedThingProvider));
    }

    @Override
    public OrgContext orgContext() {
      return orgContextProvider.get();
    }

    @Override
    public Widget widget() {
      return widgetProvider.get();
    }

    @Override
    public NamedThing namedThing() {
      return namedThingProvider.get();
    }

    @Override
    public Set<String> labels() {
      return ImmutableSet.<String>of(shout());
    }

    @Override
    public Set<Tag> tags() {
      return ImmutableSet.<Tag>copyOf(tagSet());
    }
  }
}
