import http from 'k6/http';
import { check } from 'k6';

const BASE_URL =
    __ENV.BASE_URL || 'http://host.docker.internal:8080';

const PRODUCT_ID = __ENV.PRODUCT_ID || '1';

export const options = {

    scenarios: {
        product_reads: {

            executor: 'constant-arrival-rate',

            rate: Number(__ENV.RATE || 100),

            timeUnit: '1s',

            duration: __ENV.DURATION || '60s',

            // Configurable virtual users
            preAllocatedVUs: Number(__ENV.VUS || 300),

            maxVUs: Number(__ENV.MAX_VUS || 500)
        }
    },

    summaryTrendStats: [
        'avg',
        'min',
        'med',
        'max',
        'p(90)',
        'p(95)',
        'p(99)'
    ],

    summaryTimeUnit: 'ms',

    thresholds: {

        // Less than 1% HTTP failures
        http_req_failed: ['rate<0.01'],

        // More than 99% successful checks
        checks: ['rate>0.99'],

        // No dropped iterations
        dropped_iterations: ['count==0']
    }
};

export default function () {

    // Execute product GET request
    const response = http.get(
        `${BASE_URL}/api/products/${PRODUCT_ID}`,
        {
            timeout: '5s'
        }
    );

    // Validate API response
    const success = check(response, {

        'status is 200': (r) =>
            r.status === 200,

        'correct product returned': (r) => {
            try {
                return String(r.json('id')) === PRODUCT_ID;
            } catch {
                return false;
            }
        }
    });

    // Log detailed information for failed requests
    if (!success) {

        console.error(JSON.stringify({
            status: response.status,
            error: response.error,
            errorCode: response.error_code,
            duration: response.timings.duration,
            blocked: response.timings.blocked,
            connecting: response.timings.connecting,
            waiting: response.timings.waiting
        }));
    }
}
