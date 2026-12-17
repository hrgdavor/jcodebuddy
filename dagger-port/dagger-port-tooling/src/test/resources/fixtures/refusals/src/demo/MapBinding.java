package demo;

import dagger.Module;
import dagger.Provides;
import dagger.multibindings.IntoMap;

@Module
public class MapBinding {

	@Provides @IntoMap
	public static String mapContrib() {
		return "x";
	}
}