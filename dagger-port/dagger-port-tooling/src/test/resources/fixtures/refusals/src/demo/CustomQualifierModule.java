package demo;

import dagger.Module;
import dagger.Provides;

@Module
public class CustomQualifierModule {

	@Provides
	public String qualified(@MyQualifier String value) {
		return value;
	}
}