package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata
@QualifierMetadata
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
public final class ComponentAware_Factory implements Factory<ComponentAware> {
  private final Provider<GraphComponent> componentProvider;

  public ComponentAware_Factory(Provider<GraphComponent> componentProvider) {
    this.componentProvider = componentProvider;
  }

  @Override
  public ComponentAware get() {
    return newInstance(componentProvider.get());
  }

  public static ComponentAware_Factory create(javax.inject.Provider<GraphComponent> componentProvider) {
    return new ComponentAware_Factory(Providers.asDaggerProvider(componentProvider));
  }

  public static ComponentAware_Factory create(Provider<GraphComponent> componentProvider) {
    return new ComponentAware_Factory(componentProvider);
  }

  public static ComponentAware newInstance(GraphComponent component) {
    return new ComponentAware(component);
  }
}
