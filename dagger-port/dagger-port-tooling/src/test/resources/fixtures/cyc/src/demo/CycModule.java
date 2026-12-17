package demo;

import java.lang.reflect.Proxy;

import dagger.Lazy;
import dagger.Module;
import dagger.Provides;

import javax.inject.Singleton;

@Module
public class CycModule {

	@Provides @Singleton
	Alpha provideAlpha(Lazy<AlphaImpl> impl) {
		return proxy(Alpha.class, impl);
	}

	@Provides @Singleton
	Beta provideBeta(Lazy<BetaImpl> impl) {
		return proxy(Beta.class, impl);
	}

	private static <T> T proxy(Class<T> iface, Lazy<? extends T> impl) {
		return iface.cast(Proxy.newProxyInstance(iface.getClassLoader(),
				new Class<?>[] {iface},
				(p, method, args) -> method.invoke(impl.get(), args)));
	}
}