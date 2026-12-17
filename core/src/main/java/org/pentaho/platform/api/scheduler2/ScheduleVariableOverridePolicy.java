/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.api.scheduler2;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IConfiguration;
import org.pentaho.platform.api.engine.ISystemConfig;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

public final class ScheduleVariableOverridePolicy {

  private static final Log LOG = LogFactory.getLog( ScheduleVariableOverridePolicy.class );

  private static final String PLUGIN_CONFIGURATION_ID = "pdi-platform-plugin";
  private static final String PREFER_KETTLE_PROPERTIES_PROPERTY =
    "settings/prefer_kettle_properties_for_legacy_schedules";
  private static final String PREFER_KETTLE_PROPERTIES_SYSTEM_PROPERTY =
    "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
  private static final String SCHEDULER_VARIABLE_OVERRIDES_TRACKED = "kettleVariablesOverrideTracked";
  private static final String VARIABLES = "variables";

  private ScheduleVariableOverridePolicy() {
  }

  public static Set<String> getStoredVariableNamesToIgnore( Map<String, Object> jobParams ) {
    if ( isOverrideTracked( jobParams ) || !shouldPreferKettlePropertiesForLegacySchedules() ) {
      return Collections.emptySet();
    }

    Object variables = jobParams.get( VARIABLES );
    if ( !( variables instanceof Map ) ) {
      return Collections.emptySet();
    }

    Set<String> names = new HashSet<>();
    Map<?, ?> variableMap = (Map<?, ?>) variables;
    variableMap.forEach( ( name, value ) -> {
      if ( name != null && isBlank( value ) ) {
        names.add( name.toString() );
      }
    } );
    return names;
  }

  private static boolean isOverrideTracked( Map<String, Object> jobParams ) {
    return "true".equalsIgnoreCase( String.valueOf(
      jobParams.get( SCHEDULER_VARIABLE_OVERRIDES_TRACKED ) ) );
  }

  private static boolean shouldPreferKettlePropertiesForLegacySchedules() {
    String value = getPluginProperty();
    if ( value == null ) {
      value = System.getProperty( PREFER_KETTLE_PROPERTIES_SYSTEM_PROPERTY );
    }
    return "true".equalsIgnoreCase( value ) || "Y".equalsIgnoreCase( value );
  }

  private static String getPluginProperty() {
    try {
      ISystemConfig systemConfig = PentahoSystem.get( ISystemConfig.class );
      if ( systemConfig != null ) {
        IConfiguration configuration = systemConfig.getConfiguration( PLUGIN_CONFIGURATION_ID );
        if ( configuration != null ) {
          Properties properties = configuration.getProperties();
          if ( properties != null ) {
            String value = properties.getProperty( PREFER_KETTLE_PROPERTIES_PROPERTY );
            return isBlank( value ) ? null : value.trim();
          }
        }
      }
    } catch ( IOException e ) {
      LOG.warn( "The PDI scheduler settings could not be loaded.", e );
    }
    return null;
  }

  private static boolean isBlank( Object value ) {
    return value == null || value.toString().trim().isEmpty();
  }
}
