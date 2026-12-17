Papoose OSGi Event Admin Service
=====
<em>An OSGi Event Admin Service implementation.</em>

[![Build](https://github.com/papoose/papoose-event/actions/workflows/build.yml/badge.svg)](https://github.com/papoose/papoose-event/actions/workflows/build.yml)
[![Coverage Status](https://coveralls.io/repos/github/papoose/papoose-event/badge.svg?branch=master)](https://coveralls.io/github/papoose/papoose-event?branch=master)
[![TCK](https://img.shields.io/endpoint?url=https://papoose.github.io/papoose-tck/papoose-event/tck.json)](https://github.com/papoose/papoose-tck/blob/gh-pages/papoose-event/STATUS.md)
[![TCK + tests coverage](https://img.shields.io/endpoint?url=https://papoose.github.io/papoose-tck/papoose-event/coverage.json)](https://github.com/papoose/papoose-tck/blob/gh-pages/papoose-event/STATUS.md)

The Event Admin service provides a place for bundles to publish events, regardless of their destination. It is also used by Event Handlers to subscribe to specific types of events.

Events are published under a topic, together with a number of event properties.  Event Handlers can specify a filter to control the Events they receive on a very fine grained basis.

### More Resources ###

*  Discuss Papoose at [https://groups.google.com/g/papoose-r4](https://groups.google.com/g/papoose-r4)
*  Learn even more at [https://www.papoose-r4.org](https://www.papoose-r4.org)
*  Check out code at [https://github.com/papoose/papoose-event](https://github.com/papoose/papoose-event)
