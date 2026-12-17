package demo;

import dagger.Lazy;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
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
public final class AlphaImpl_Factory implements Factory<AlphaImpl> {
  private final Provider<Beta> betaProvider;

  public AlphaImpl_Factory(Provider<Beta> betaProvider) {
    this.betaProvider = betaProvider;
  }

  @Override
  public AlphaImpl get() {
    return newInstance(DoubleCheck.lazy(betaProvider));
  }

  public static AlphaImpl_Factory create(javax.inject.Provider<Beta> betaProvider) {
    return new AlphaImpl_Factory(Providers.asDaggerProvider(betaProvider));
  }

  public static AlphaImpl_Factory create(Provider<Beta> betaProvider) {
    return new AlphaImpl_Factory(betaProvider);
  }

  public static AlphaImpl newInstance(Lazy<Beta> beta) {
    return new AlphaImpl(beta);
  }
}
