package io.mosip.proxy.abis.configuration;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * Datashare CBEFF URLs use the Kubernetes DNS name {@code datashare.datashare}.
 * The auth-adapter {@code selfTokenRestTemplate} is load-balanced, so that host
 * is treated as a discovery service id and logs
 * {@code No servers available for service: datashare.datashare}. This bean keeps
 * the token interceptors and talks to that host over plain DNS instead.
 */
@Configuration
public class DatashareClientConfig {

	@Bean
	@Qualifier("datashareRestTemplate")
	public RestTemplate datashareRestTemplate(
			@Autowired(required = false) @Qualifier("selfTokenRestTemplate") RestTemplate source) {
		RestTemplate template = new RestTemplate();
		if (source != null) {
			template.setMessageConverters(new ArrayList<>(source.getMessageConverters()));
			if (source.getErrorHandler() != null) {
				template.setErrorHandler(source.getErrorHandler());
			}
			List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>();
			for (ClientHttpRequestInterceptor interceptor : source.getInterceptors()) {
				if (!isLoadBalancerInterceptor(interceptor)) {
					interceptors.add(interceptor);
				}
			}
			template.setInterceptors(interceptors);
		}
		template.setRequestFactory(new SimpleClientHttpRequestFactory());
		return template;
	}

	private static boolean isLoadBalancerInterceptor(ClientHttpRequestInterceptor interceptor) {
		String name = interceptor.getClass().getName();
		return name.contains("LoadBalancer") || name.contains("loadbalancer");
	}
}
