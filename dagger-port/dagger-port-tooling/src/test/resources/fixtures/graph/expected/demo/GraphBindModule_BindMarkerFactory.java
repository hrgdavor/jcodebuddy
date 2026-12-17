package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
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
public final class GraphBindModule_BindMarkerFactory implements Factory<Marker> {
  private final Provider<MarkerImpl> implProvider;

  public GraphBindModule_BindMarkerFactory(Provider<MarkerImpl> implProvider) {
    this.implProvider = implProvider;
  }

  @Override
  public Marker get() {
    return bindMarker(implProvider.get());
  }

  public static GraphBindModule_BindMarkerFactory create(javax.inject.Provider<MarkerImpl> implProvider) {
    return new GraphBindModule_BindMarkerFactory(Providers.asDaggerProvider(implProvider));
  }

  public static GraphBindModule_BindMarkerFactory create(Provider<MarkerImpl> implProvider) {
    return new GraphBindModule_BindMarkerFactory(implProvider);
  }

  public static Marker bindMarker(MarkerImpl impl) {
    return impl;
  }
}
