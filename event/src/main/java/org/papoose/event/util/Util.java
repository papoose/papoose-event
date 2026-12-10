// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import java.util.concurrent.TimeUnit;


/**
 * @version $Revision: $ $Date: $
 */
public class Util
{
    public static int parseInt(Object property, int defaultValue)
    {
        try
        {
            if (property instanceof String) return Integer.parseInt((String) property);
            if (property instanceof Integer) return (Integer) property;
            if (property instanceof Long) return ((Long) property).intValue();
            if (property != null) return Integer.parseInt(property.toString());
        }
        catch (NumberFormatException ignore)
        {
        }

        return defaultValue;
    }

    public static TimeUnit parseTimeUnit(Object property, TimeUnit defaultValue)
    {
        try
        {
            if (property instanceof String) return TimeUnit.valueOf((String) property);
            if (property instanceof TimeUnit) return (TimeUnit) property;
            if (property != null) return TimeUnit.valueOf(property.toString());
        }
        catch (IllegalArgumentException ignore)
        {
        }

        return defaultValue;
    }

    public static boolean parseBoolean(Object property, boolean defaultValue)
    {
        if (property instanceof String) return Boolean.valueOf((String) property);
        if (property instanceof Boolean) return (Boolean) property;
        if (property != null) return Boolean.valueOf(property.toString());

        return defaultValue;
    }

    private Util() {}
}
