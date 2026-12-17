package demo;

import dagger.Lazy;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata("javax.inject.Singleton")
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
public final class GraphModule_ProvideWidgetFactory implements Factory<Widget> {
  private final GraphModule module;

  private final Provider<Service> serviceProvider;

  private final Provider<Tag> tagProvider;

  private final Provider<String> joinProvider;

  public GraphModule_ProvideWidgetFactory(GraphModule module, Provider<Service> serviceProvider, Provider<Tag> tagProvider, Provider<String> joinProvider) {
    this.module = module;
    this.serviceProvider = serviceProvider;
    this.tagProvider = tagProvider;
    this.joinProvider = joinProvider;
  }

  @Override
  public Widget get() {
    return provideWidget(module, serviceProvider.get(), DoubleCheck.lazy(tagProvider), joinProvider.get());
  }

  public static GraphModule_ProvideWidgetFactory create(GraphModule module, javax.inject.Provider<Service> serviceProvider, javax.inject.Provider<Tag> tagProvider, javax.inject.Provider<String> joinProvider) {
    return new GraphModule_ProvideWidgetFactory(module, Providers.asDaggerProvider(serviceProvider), Providers.asDaggerProvider(tagProvider), Providers.asDaggerProvider(joinProvider));
  }

  public static GraphModule_ProvideWidgetFactory create(GraphModule module, Provider<Service> serviceProvider, Provider<Tag> tagProvider, Provider<String> joinProvider) {
    return new GraphModule_ProvideWidgetFactory(module, serviceProvider, tagProvider, joinProvider);
  }

  public static Widget provideWidget(GraphModule instance, Service service, Lazy<Tag> lazyTag, String join) {
    return Preconditions.checkNotNullFromProvides(instance.provideWidget(service, lazyTag, join));
  }
}
