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
public final class BetaImpl_Factory implements Factory<BetaImpl> {
  private final Provider<Alpha> alphaProvider;

  public BetaImpl_Factory(Provider<Alpha> alphaProvider) {
    this.alphaProvider = alphaProvider;
  }

  @Override
  public BetaImpl get() {
    return newInstance(alphaProvider.get());
  }

  public static BetaImpl_Factory create(javax.inject.Provider<Alpha> alphaProvider) {
    return new BetaImpl_Factory(Providers.asDaggerProvider(alphaProvider));
  }

  public static BetaImpl_Factory create(Provider<Alpha> alphaProvider) {
    return new BetaImpl_Factory(alphaProvider);
  }

  public static BetaImpl newInstance(Alpha alpha) {
    return new BetaImpl(alpha);
  }
}
